package myau.module.modules;

import myau.Myau;
import myau.event.EventTarget;
import myau.event.types.EventType;
import myau.event.types.Priority;
import myau.events.LoadWorldEvent;
import myau.events.MoveInputEvent;
import myau.events.PacketEvent;
import myau.events.UpdateEvent;
import myau.management.RotationState;
import myau.module.Category;
import myau.module.Module;
import myau.property.properties.BooleanProperty;
import myau.property.properties.FloatProperty;
import myau.property.properties.ModeProperty;
import myau.util.ItemUtil;
import myau.util.MoveUtil;
import myau.util.PacketUtil;
import myau.util.TeamUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemEgg;
import net.minecraft.item.ItemFishingRod;
import net.minecraft.item.ItemSnowball;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.play.client.C07PacketPlayerDigging;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.network.play.client.C09PacketHeldItemChange;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import org.lwjgl.input.Mouse;

/**
 * Adapted from Yuri AutoProjectileModule for AIMyau (Forge 1.8.9).
 * Automatically throws snowballs/eggs/rod with predictive rotation.
 * Prefer KillAura target; if none, scan entities within target-range.
 */
public class AutoProjectile extends Module {

    private static final int MAX_THROW_TICKS = 12;
    private static final int MAX_FLIGHT_TICKS = 60;
    private static final double ROD_MAX_RANGE = 6.0;
    private static final double LAUNCH_SPEED = 1.5;
    private static final double THROWN_GRAVITY = 0.03;
    private static final double THROWN_DRAG = 0.99;
    private static final double HOOK_GRAVITY = 0.03;
    private static final double HOOK_DRAG = 0.92;
    private static final float ROTATION_THRESHOLD = 1.5f;

    public final FloatProperty targetRange = new FloatProperty("target-range", 10.0F, 4.0F, 15.0F);
    public final ModeProperty swapMode = new ModeProperty("swap-mode", 0, new String[]{"CLIENT", "SERVER"});
    public final BooleanProperty rotation = new BooleanProperty("rotation", true);
    public final BooleanProperty lineOfSight = new BooleanProperty("line-of-sight", true);
    public final BooleanProperty moveFix = new BooleanProperty("move-fix", true);
    public final BooleanProperty onlyWhenAura = new BooleanProperty("only-when-aura", false);
    public final BooleanProperty onlyClick = new BooleanProperty("only-click", true);
    public final ModeProperty clickMode = new ModeProperty("click-mode", 0, new String[]{"LEFT", "RIGHT", "MIDDLE"}, this.onlyClick::getValue);
    public final BooleanProperty onlyWeapon = new BooleanProperty("only-weapon", false);
    public final BooleanProperty botCheck = new BooleanProperty("bot-check", true);
    public final BooleanProperty teams = new BooleanProperty("teams", true);

    private enum State {
        IDLE, AIMING, THROWING
    }

    private State state = State.IDLE;
    private EntityLivingBase target = null;
    private float[] heldRots = null;
    private int pendingSlot = -1;
    private int previousSlot = -1;
    private long lastThrowTime = 0L;
    private int swapBackTicks = -1;
    private int throwTicks = 0;
    private int cooldown = 0;
    private boolean serverBlocking = false;
    private boolean blockThisTick = false;
    private boolean sendingOwn = false;

    public AutoProjectile() {
        super("AutoProjectile", "Automatically throws projectiles and fishing rod with predictive aim", Category.COMBAT, 0, false, false);
    }

    @EventTarget
    public void onPacket(PacketEvent event) {
        if (!this.isEnabled() || event.getType() != EventType.SEND || sendingOwn) {
            return;
        }

        Packet<?> packet = event.getPacket();

        if (packet instanceof C03PacketPlayer) {
            blockThisTick = false;
            return;
        }

        if (packet instanceof C09PacketHeldItemChange) {
            serverBlocking = false;
            return;
        }

        // Only touch sword block / unblock packets while WE are mid throw.
        // Never cancel normal right-click (food, bow, rod, blocks, etc.).
        boolean busy = state == State.AIMING || state == State.THROWING;

        if (packet instanceof C07PacketPlayerDigging) {
            C07PacketPlayerDigging dig = (C07PacketPlayerDigging) packet;
            if (dig.getStatus() != C07PacketPlayerDigging.Action.RELEASE_USE_ITEM) {
                return;
            }
            if (busy) {
                // avoid double-unblock / fighting KillAura auto-block during our throw
                event.setCancelled(true);
                return;
            }
            if (serverBlocking) {
                serverBlocking = false;
                blockThisTick = true;
            }
            return;
        }

        if (packet instanceof C08PacketPlayerBlockPlacement) {
            ItemStack stack = ((C08PacketPlayerBlockPlacement) packet).getStack();
            if (stack == null || !(stack.getItem() instanceof ItemSword)) {
                return;
            }
            if (busy) {
                event.setCancelled(true);
                return;
            }
            serverBlocking = true;
            blockThisTick = true;
        }
    }

    @EventTarget(Priority.HIGH)
    public void onUpdate(UpdateEvent event) {
        if (!this.isEnabled() || event.getType() != EventType.PRE) {
            return;
        }

        if (mc.thePlayer == null || mc.theWorld == null) {
            forceReset();
            return;
        }

        if (cooldown > 0) {
            cooldown--;
        }

        // Don't interfere with Scaffold
        Scaffold scaffold = (Scaffold) Myau.moduleManager.modules.get(Scaffold.class);
        if (scaffold != null && scaffold.isEnabled()) {
            abort();
            return;
        }

        KillAura aura = (KillAura) Myau.moduleManager.modules.get(KillAura.class);
        boolean hasAura = aura != null && aura.isEnabled();

        if (state == State.AIMING) {
            boolean slotValid = pendingSlot != -1 && mc.thePlayer.inventory.getStackInSlot(pendingSlot) != null;
            if (!slotValid || target == null || target.isDead) {
                abort();
                return;
            }
            // too close: cancel throw and swap back immediately
            if (mc.thePlayer.getDistanceToEntity(target) <= 3.0f) {
                abort();
                return;
            }
            applyHeldRotation(event);
            performThrow(pendingSlot);
            return;
        }

        if (state == State.THROWING) {
            // too close: cancel remaining throw window and swap back immediately
            if (target != null && mc.thePlayer.getDistanceToEntity(target) <= 3.0f) {
                finishThrow();
                return;
            }
            applyHeldRotation(event);
            throwTicks++;
            swapBackTicks--;
            if (swapBackTicks <= 0 || throwTicks >= MAX_THROW_TICKS) {
                finishThrow();
            }
            return;
        }

        // IDLE: find target
        // only-when-aura: require KillAura enabled (still allows own scan beyond aura range)
        if (onlyWhenAura.getValue() && !hasAura) {
            abort();
            return;
        }

        EntityLivingBase candidate = findCandidate(aura, hasAura);
        if (candidate == null) {
            abort();
            return;
        }

        float dist = mc.thePlayer.getDistanceToEntity(candidate);
        int slot = getProjectileSlot(dist);
        if (slot == -1) {
            abort();
            return;
        }

        // Prefer throwing outside close melee range, or when target recently took damage
        float auraRange = 4.0f;
        if (aura != null && aura.attackRange != null) {
            auraRange = aura.attackRange.getValue();
        }
        if (dist >= Math.max(auraRange, 4.0f) || candidate.hurtTime >= 3) {
            // ok when far enough OR hurtTime high (combo window)
        } else if (dist <= 3.0f) {
            // hard-skip very close without hurtTime
            return;
        }

        long delay = delayFor(dist);
        long now = System.currentTimeMillis();
        if (now - lastThrowTime < delay) {
            return;
        }
        if (blockThisTick) {
            return;
        }
        if (Myau.playerStateManager.digging || Myau.playerStateManager.placing) {
            return;
        }
        // only-weapon: require currently holding a sword/weapon before swapping to projectile
        if (onlyWeapon.getValue() && !ItemUtil.hasRawUnbreakingEnchant()) {
            return;
        }
        // only-mid-click: only work while middle mouse button is held
        if (onlyClick.getValue() && !Mouse.isButtonDown(clickMode.getValue())) {
            return;
        }

        beginThrow(slot, candidate, event);
    }

    /**
     * 1) Prefer KillAura current target if alive and within target-range
     * 2) Otherwise scan loaded entities within target-range (nearest player first)
     */
    private EntityLivingBase findCandidate(KillAura aura, boolean hasAura) {
        float range = targetRange.getValue();

        if (hasAura && aura != null) {
            EntityLivingBase auraTarget = aura.getTarget();
            // Accept whatever KillAura already locked (player or mob), only check basic validity + range
            if (isAliveInRange(auraTarget, range)) {
                return auraTarget;
            }
        }

        EntityLivingBase best = null;
        double bestDist = range + 0.001;

        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityPlayer)) {
                continue;
            }
            EntityLivingBase living = (EntityLivingBase) entity;
            if (!isValidScanTarget(living, range)) {
                continue;
            }
            double d = mc.thePlayer.getDistanceToEntity(living);
            if (d < bestDist) {
                bestDist = d;
                best = living;
            }
        }
        return best;
    }

    private boolean isAliveInRange(EntityLivingBase entity, float range) {
        if (entity == null || entity == mc.thePlayer || entity.isDead || entity.getHealth() <= 0.0F) {
            return false;
        }
        if (!TeamUtil.isEntityLoaded(entity)) {
            return false;
        }
        return mc.thePlayer.getDistanceToEntity(entity) <= range;
    }

    private boolean isValidScanTarget(EntityLivingBase entity, float range) {
        if (!isAliveInRange(entity, range)) {
            return false;
        }
        if (!(entity instanceof EntityPlayer)) {
            return false;
        }
        EntityPlayer player = (EntityPlayer) entity;
        // always skip friends / self
        if (TeamUtil.isFriend(player)) {
            return false;
        }
        // optional filters
        if (botCheck.getValue() && TeamUtil.isBot(player)) {
            return false;
        }
        if (teams.getValue() && TeamUtil.isSameTeam(player)) {
            return false;
        }
        return true;
    }

    @EventTarget
    public void onLoadWorld(LoadWorldEvent event) {
        forceReset();
    }

    @Override
    public void onDisabled() {
        forceReset();
    }

    private long delayFor(float dist) {
        if (dist <= 3.0f) return Long.MAX_VALUE;
        if (dist <= 5.0f) return 550L;
        if (dist <= 6.0f) return 450L;
        if (dist <= 7.0f) return 350L;
        return 250L;
    }

    private int getProjectileSlot(float dist) {
        int rod = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = mc.thePlayer.inventory.getStackInSlot(i);
            if (stack == null) continue;
            Item item = stack.getItem();
            if (item instanceof ItemSnowball || item instanceof ItemEgg) {
                return i;
            }
            if (item instanceof ItemFishingRod && rod == -1 && dist <= ROD_MAX_RANGE) {
                rod = i;
            }
        }
        return rod;
    }

    private void beginThrow(int slot, EntityLivingBase entity, UpdateEvent event) {
        ItemStack stack = mc.thePlayer.inventory.getStackInSlot(slot);
        if (stack == null) return;

        Item item = stack.getItem();

        // rotation off: never turn head; throw only if current aim is predicted to hit target
        if (!rotation.getValue()) {
            if (!canHitWithCurrentAim(entity, item)) {
                return;
            }
            lastThrowTime = System.currentTimeMillis();
            target = entity;
            pendingSlot = slot;
            previousSlot = mc.thePlayer.inventory.currentItem;
            heldRots = null;

            boolean unblock = serverBlocking;
            if (unblock) {
                sendingOwn = true;
                PacketUtil.sendPacket(new C07PacketPlayerDigging(
                        C07PacketPlayerDigging.Action.RELEASE_USE_ITEM,
                        BlockPos.ORIGIN,
                        EnumFacing.DOWN
                ));
                sendingOwn = false;
                serverBlocking = false;
                mc.thePlayer.stopUsingItem();
                state = State.AIMING;
                return;
            }
            performThrow(slot);
            return;
        }

        // rotation on: solve aim angles, rotate if needed, then throw
        float[] rots = solveRotations(entity, item);
        if (rots == null) return;

        lastThrowTime = System.currentTimeMillis();
        target = entity;
        pendingSlot = slot;
        previousSlot = mc.thePlayer.inventory.currentItem;

        boolean rotate = needsRotation(rots);
        heldRots = rotate ? rots : null;
        if (rotate) {
            applyHeldRotation(event);
        }

        boolean unblock = serverBlocking;
        if (unblock) {
            sendingOwn = true;
            PacketUtil.sendPacket(new C07PacketPlayerDigging(
                    C07PacketPlayerDigging.Action.RELEASE_USE_ITEM,
                    BlockPos.ORIGIN,
                    EnumFacing.DOWN
            ));
            sendingOwn = false;
            serverBlocking = false;
            mc.thePlayer.stopUsingItem();
        }

        if (rotate || unblock) {
            state = State.AIMING;
            return;
        }

        performThrow(slot);
    }

    private void performThrow(int slot) {
        state = State.THROWING;
        throwTicks = 0;
        lastThrowTime = System.currentTimeMillis();
        pendingSlot = -1;

        ItemStack stack = mc.thePlayer.inventory.getStackInSlot(slot);
        if (stack == null) {
            abort();
            return;
        }

        Item item = stack.getItem();
        int storeDelay = item instanceof ItemFishingRod ? 200 : 80;
        swapBackTicks = Math.max(2, storeDelay / 50);

        boolean serverSwap = swapMode.getValue() == 1; // SERVER

        if (serverSwap) {
            // Server-side swap via packet
            if (slot != mc.thePlayer.inventory.currentItem) {
                PacketUtil.sendPacket(new C09PacketHeldItemChange(slot));
            }
            mc.thePlayer.inventory.currentItem = slot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
        } else {
            // Client-only swap
            mc.thePlayer.inventory.currentItem = slot;
        }

        ItemStack current = mc.thePlayer.inventory.getCurrentItem();
        if (current != null) {
            mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, current);
            mc.entityRenderer.itemRenderer.resetEquippedProgress2();
        }
    }

    private void finishThrow() {
        boolean serverSwap = swapMode.getValue() == 1;

        if (previousSlot >= 0 && previousSlot <= 8) {
            if (serverSwap) {
                if (previousSlot != mc.thePlayer.inventory.currentItem) {
                    PacketUtil.sendPacket(new C09PacketHeldItemChange(previousSlot));
                }
                mc.thePlayer.inventory.currentItem = previousSlot;
                if (mc.playerController != null) {
                    mc.playerController.updateController();
                }
            } else {
                mc.thePlayer.inventory.currentItem = previousSlot;
            }
        }

        state = State.IDLE;
        target = null;
        heldRots = null;
        pendingSlot = -1;
        previousSlot = -1;
        swapBackTicks = -1;
        throwTicks = 0;
        cooldown = 1;
    }

    private void abort() {
        if (state == State.THROWING) {
            finishThrow();
        } else {
            state = State.IDLE;
            target = null;
            heldRots = null;
            pendingSlot = -1;
            previousSlot = -1;
            swapBackTicks = -1;
            throwTicks = 0;
        }
    }

    private void forceReset() {
        if (state == State.THROWING && mc.thePlayer != null) {
            if (previousSlot >= 0 && previousSlot <= 8) {
                boolean serverSwap = swapMode.getValue() == 1;
                if (serverSwap) {
                    PacketUtil.sendPacket(new C09PacketHeldItemChange(previousSlot));
                    mc.thePlayer.inventory.currentItem = previousSlot;
                    if (mc.playerController != null) {
                        mc.playerController.updateController();
                    }
                } else {
                    mc.thePlayer.inventory.currentItem = previousSlot;
                }
            }
        }
        state = State.IDLE;
        target = null;
        heldRots = null;
        pendingSlot = -1;
        previousSlot = -1;
        swapBackTicks = -1;
        throwTicks = 0;
        cooldown = 0;
        serverBlocking = false;
        blockThisTick = false;
        sendingOwn = false;
    }

    private void applyHeldRotation(UpdateEvent event) {
        if (heldRots == null || event == null) return;
        // priority 2 so it can override KillAura silent rotations while throwing
        event.setRotation(heldRots[0], heldRots[1], 2);
        // silent move-fix: keep movement aligned to server yaw (same idea as KillAura SILENT)
        if (moveFix.getValue()) {
            event.setPervRotation(heldRots[0], 2);
        }
    }

    @EventTarget
    public void onMove(MoveInputEvent event) {
        if (!this.isEnabled() || !moveFix.getValue()) {
            return;
        }
        if (state != State.AIMING && state != State.THROWING) {
            return;
        }
        if (heldRots == null || !MoveUtil.isForwardPressed()) {
            return;
        }
        // Match KillAura SILENT: correct strafe while silent rotating
        if (RotationState.isActived()) {
            MoveUtil.fixStrafe(RotationState.getSmoothedYaw());
        } else {
            MoveUtil.fixStrafe(heldRots[0]);
        }
    }

    private boolean needsRotation(float[] rots) {
        float yawDiff = Math.abs(MathHelper.wrapAngleTo180_float(rots[0] - mc.thePlayer.rotationYaw));
        float pitchDiff = Math.abs(rots[1] - mc.thePlayer.rotationPitch);
        return yawDiff > ROTATION_THRESHOLD || pitchDiff > ROTATION_THRESHOLD;
    }

    /**
     * Simulate projectile from the player's current yaw/pitch.
     * Returns true if the path is predicted to intersect the target (with movement prediction).
     * Used when rotation is disabled — no ROTATION_THRESHOLD check.
     */
    private boolean canHitWithCurrentAim(EntityLivingBase entity, Item item) {
        boolean rod = item instanceof ItemFishingRod;
        double gravity = rod ? HOOK_GRAVITY : THROWN_GRAVITY;
        double drag = rod ? HOOK_DRAG : THROWN_DRAG;

        double eyeX = mc.thePlayer.posX;
        double eyeY = mc.thePlayer.posY + (double) mc.thePlayer.getEyeHeight() - 0.1;
        double eyeZ = mc.thePlayer.posZ;

        if (lineOfSight.getValue()) {
            Vec3 from = new Vec3(eyeX, eyeY + 0.1, eyeZ);
            Vec3 to = new Vec3(entity.posX, entity.posY + (double) entity.height * 0.7, entity.posZ);
            if (mc.theWorld.rayTraceBlocks(from, to) != null) {
                return false;
            }
        }

        float yaw = mc.thePlayer.rotationYaw;
        float pitch = mc.thePlayer.rotationPitch;
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);

        // Same direction basis as vanilla thrown entities
        double mx = -Math.sin(yawRad) * Math.cos(pitchRad) * LAUNCH_SPEED;
        double my = -Math.sin(pitchRad) * LAUNCH_SPEED;
        double mz = Math.cos(yawRad) * Math.cos(pitchRad) * LAUNCH_SPEED;

        double x = eyeX;
        double y = eyeY;
        double z = eyeZ;

        double tVelX = entity.posX - entity.lastTickPosX;
        double tVelY = entity.posY - entity.lastTickPosY;
        double tVelZ = entity.posZ - entity.lastTickPosZ;

        final double expand = 0.35;
        double halfW = entity.width * 0.5 + expand;

        for (int t = 1; t <= MAX_FLIGHT_TICKS; t++) {
            double nx = x + mx;
            double ny = y + my;
            double nz = z + mz;

            double tx = entity.posX + tVelX * t;
            double ty = entity.posY + tVelY * t;
            double tz = entity.posZ + tVelZ * t;

            double minX = tx - halfW;
            double maxX = tx + halfW;
            double minY = ty - expand;
            double maxY = ty + entity.height + expand;
            double minZ = tz - halfW;
            double maxZ = tz + halfW;

            if (segmentHitsBox(x, y, z, nx, ny, nz, minX, minY, minZ, maxX, maxY, maxZ)) {
                return true;
            }

            // stop early if projectile hits a block
            if (mc.theWorld.rayTraceBlocks(new Vec3(x, y, z), new Vec3(nx, ny, nz)) != null) {
                return false;
            }

            x = nx;
            y = ny;
            z = nz;
            mx *= drag;
            my *= drag;
            mz *= drag;
            my -= gravity;

            if (Math.sqrt(mx * mx + mz * mz) < 0.02) {
                break;
            }
        }
        return false;
    }

    private boolean segmentHitsBox(
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
    ) {
        for (int i = 0; i <= 5; i++) {
            double f = i / 5.0;
            double x = x0 + (x1 - x0) * f;
            double y = y0 + (y1 - y0) * f;
            double z = z0 + (z1 - z0) * f;
            if (x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ) {
                return true;
            }
        }
        return false;
    }

    private float[] solveRotations(EntityLivingBase entity, Item item) {
        boolean rod = item instanceof ItemFishingRod;
        double gravity = rod ? HOOK_GRAVITY : THROWN_GRAVITY;
        double drag = rod ? HOOK_DRAG : THROWN_DRAG;

        double eyeX = mc.thePlayer.posX;
        double eyeY = mc.thePlayer.posY + (double) mc.thePlayer.getEyeHeight() - 0.1;
        double eyeZ = mc.thePlayer.posZ;

        double velX = entity.posX - entity.lastTickPosX;
        double velZ = entity.posZ - entity.lastTickPosZ;
        double aimY = entity.posY + (double) entity.height * 0.7;

        double ticks = Math.max(1.0, (double) mc.thePlayer.getDistanceToEntity(entity) / LAUNCH_SPEED);
        double tx = entity.posX;
        double tz = entity.posZ;
        double pitch = 0.0;

        for (int i = 0; i < 4; i++) {
            tx = entity.posX + velX * ticks;
            tz = entity.posZ + velZ * ticks;
            double dx = tx - eyeX;
            double dz = tz - eyeZ;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            double[] sol = solvePitch(horiz, aimY - eyeY, drag, gravity);
            if (sol == null) return null;
            pitch = sol[0];
            ticks = Math.min(sol[1], 30.0);
        }

        if (lineOfSight.getValue()) {
            Vec3 from = new Vec3(eyeX, eyeY + 0.1, eyeZ);
            Vec3 to = new Vec3(tx, aimY, tz);
            if (mc.theWorld.rayTraceBlocks(from, to) != null) {
                return null;
            }
        }

        double dx = tx - eyeX;
        double dz = tz - eyeZ;
        float yaw = (float) (Math.atan2(dz, dx) * 180.0D / Math.PI) - 90.0F;
        return new float[]{
                mc.thePlayer.rotationYaw + MathHelper.wrapAngleTo180_float(yaw - mc.thePlayer.rotationYaw),
                (float) pitch
        };
    }

    private double[] solvePitch(double horiz, double dy, double drag, double gravity) {
        double prevErr = Double.NaN;
        double prevPitch = 0.0;
        double prevTicks = 0.0;
        for (double pitch = 70.0; pitch >= -80.0; pitch -= 0.5) {
            double[] r = simulate(pitch, horiz, drag, gravity);
            if (r == null) {
                prevErr = Double.NaN;
                continue;
            }
            double err = r[0] - dy;
            if (!Double.isNaN(prevErr) && prevErr < 0.0 && err >= 0.0) {
                double f = -prevErr / (err - prevErr);
                return new double[]{
                        prevPitch + (pitch - prevPitch) * f,
                        prevTicks + (r[1] - prevTicks) * f
                };
            }
            prevErr = err;
            prevPitch = pitch;
            prevTicks = r[1];
        }
        return null;
    }

    private double[] simulate(double pitch, double horiz, double drag, double gravity) {
        double rad = Math.toRadians(pitch);
        double mh = Math.cos(rad) * LAUNCH_SPEED;
        double my = -Math.sin(rad) * LAUNCH_SPEED;
        if (mh < 0.02) return null;

        double h = 0.0;
        double y = 0.0;
        for (int t = 1; t <= MAX_FLIGHT_TICKS; t++) {
            double nh = h + mh;
            double ny = y + my;
            if (nh >= horiz) {
                double f = (horiz - h) / (nh - h);
                return new double[]{y + (ny - y) * f, (t - 1) + f};
            }
            h = nh;
            y = ny;
            mh *= drag;
            my *= drag;
            my -= gravity;
            if (mh < 0.02) return null;
        }
        return null;
    }
}
