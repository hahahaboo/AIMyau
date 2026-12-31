package myau.module.modules;

import myau.Myau;
import myau.event.EventTarget;
import myau.event.types.EventType;
import myau.events.MoveInputEvent;
import myau.events.UpdateEvent;
import myau.management.RotationState;
import myau.module.Category;
import myau.module.Module;
import myau.property.properties.BooleanProperty;
import myau.property.properties.FloatProperty;
import myau.property.properties.IntProperty;
import myau.property.properties.ModeProperty;
import myau.util.MoveUtil;
import myau.util.TeamUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBow;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MathHelper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Adapted from Vape v3 BowAimbot for AIMyau (Forge 1.8.9).
 * Aims at a target with movement prediction + bow trajectory correction
 * while drawing a bow.
 * Base: AIMyau baimbot branch latest + move-fix for Silent Aim.
 */
public class BowAimbot extends Module {

    private static final Minecraft mc = Minecraft.getMinecraft();

    // Approximate fully-charged bow arrow speed factor used by Vape (charge * 2.93)
    private static final double BOW_VELOCITY_FACTOR = 2.93;
    private static final double GRAVITY = 0.05;

    public final ModeProperty sort = new ModeProperty("sort", 0, new String[]{"DISTANCE", "FOV"});
    public final IntProperty maxAngle = new IntProperty("max-angle", 90, 30, 360);
    public final FloatProperty horizontalSpeed = new FloatProperty("horizontal-speed", 5.0F, 0.1F, 15.0F);
    public final FloatProperty verticalSpeed = new FloatProperty("vertical-speed", 5.0F, 0.1F, 15.0F);
    public final BooleanProperty silentAim = new BooleanProperty("silent-aim", false);
    /** Only used while Silent Aim is on (same idea as KillAura SILENT / AutoProjectile). */
    public final BooleanProperty moveFix = new BooleanProperty("move-fix", true, this.silentAim::getValue);
    public final BooleanProperty targetInvisibles = new BooleanProperty("target-invisibles", false);
    public final BooleanProperty players = new BooleanProperty("players", true);
    public final BooleanProperty mobs = new BooleanProperty("mobs", false);
    public final BooleanProperty teams = new BooleanProperty("teams", true);
    public final BooleanProperty botCheck = new BooleanProperty("bot-check", true);
    public final BooleanProperty throughWalls = new BooleanProperty("through-walls", false);

    private float currentYaw;
    private float currentPitch;
    /** True for the rest of the tick after we applied silent server rotation. */
    private boolean silentRotating;
    private final Map<Integer, VelocitySample> velocityMap = new HashMap<>();

    public BowAimbot() {
        super("BowAimbot", "Aims at a target with prediction + bow trajectory correction", Category.COMBAT, 0, false, false);
    }

    @Override
    public void onEnabled() {
        if (mc.thePlayer != null) {
            this.currentYaw = mc.thePlayer.rotationYaw;
            this.currentPitch = mc.thePlayer.rotationPitch;
        }
        this.silentRotating = false;
        this.velocityMap.clear();
    }

    @Override
    public void onDisabled() {
        this.silentRotating = false;
        this.velocityMap.clear();
    }

    @EventTarget
    public void onUpdate(UpdateEvent event) {
        if (!this.isEnabled() || event.getType() != EventType.PRE) {
            return;
        }
        if (mc.thePlayer == null || mc.theWorld == null) {
            return;
        }

        this.silentRotating = false;

        if (!isDrawingBow()) {
            this.currentYaw = mc.thePlayer.rotationYaw;
            this.currentPitch = mc.thePlayer.rotationPitch;
            this.velocityMap.clear();
            return;
        }

        EntityLivingBase target = findTarget();
        if (target == null) {
            this.currentYaw = mc.thePlayer.rotationYaw;
            this.currentPitch = mc.thePlayer.rotationPitch;
            return;
        }

        // Charge progress 0..1 (ItemBow charging uses use duration)
        int useCount = mc.thePlayer.getItemInUseDuration();
        float charge = Math.min(1.0F, (float) useCount / 20.0F);
        if (charge < 0.1F) {
            charge = 0.1F;
        }

        float[] aim = calculateAim(target, charge, this.currentYaw);
        float yawDelta = aim[0];
        float targetPitch = aim[1];

        // Clamp per-tick rotation speed (like Vape)
        float hSpeed = this.horizontalSpeed.getValue();
        if (yawDelta > hSpeed) {
            yawDelta = hSpeed;
        } else if (yawDelta < -hSpeed) {
            yawDelta = -hSpeed;
        }

        float newYaw = this.currentYaw + yawDelta;
        float pitchDelta = -(this.currentPitch - targetPitch);
        float vSpeed = this.verticalSpeed.getValue();
        if (pitchDelta > vSpeed) {
            pitchDelta = vSpeed;
        } else if (pitchDelta < -vSpeed) {
            pitchDelta = -vSpeed;
        }
        float newPitch = this.currentPitch + pitchDelta;
        newPitch = MathHelper.clamp_float(newPitch, -90.0F, 90.0F);

        this.currentYaw = newYaw;
        this.currentPitch = newPitch;

        if (this.silentAim.getValue()) {
            // Silent: only change server rotations via UpdateEvent (do not touch client view)
            event.setRotation(newYaw, newPitch, 1);
            event.setPervRotation(newYaw, 1);
            this.silentRotating = true;
        } else {
            // Non-silent: client visual aim via RotationManager (baimbot branch behavior)
            Myau.rotationManager.setRotation(newYaw, newPitch, 1, true);
        }
    }

    /**
     * Correct strafe while silent-aiming so WASD follows server yaw, not client look.
     * Only active when Silent Aim + move-fix are both on.
     */
    @EventTarget
    public void onMove(MoveInputEvent event) {
        if (!this.isEnabled() || !this.silentAim.getValue()) {
            return;
        }
        if (!this.silentRotating || !MoveUtil.isForwardPressed()) {
            return;
        }
        if (RotationState.isActived() && RotationState.getPriority() == 1.0F) {
            MoveUtil.fixStrafe(RotationState.getSmoothedYaw());
        } else {
            MoveUtil.fixStrafe(this.currentYaw);
        }
    }

    private boolean isDrawingBow() {
        if (!mc.thePlayer.isUsingItem()) {
            return false;
        }
        ItemStack stack = mc.thePlayer.getItemInUse();
        return stack != null && stack.getItem() instanceof ItemBow;
    }

    /**
     * Returns [yawDelta (relative to currentYaw), absolute pitch].
     * Mirrors Vape's prediction + trajectory math.
     */
    private float[] calculateAim(EntityLivingBase target, float charge, float currentYaw) {
        double motionX = target.posX - target.prevPosX;
        double motionZ = target.posZ - target.prevPosZ;
        double motionY = target.posY - target.prevPosY;

        if (motionX != 0.0 || motionZ != 0.0) {
            VelocitySample sample = this.velocityMap.get(target.getEntityId());
            if (sample == null) {
                sample = new VelocitySample(motionX, motionZ);
                this.velocityMap.put(target.getEntityId(), sample);
            } else {
                sample.add(motionX, motionZ, mc.thePlayer.ticksExisted);
            }
        }

        double[] avgMotion = (motionX == 0.0 && motionZ == 0.0)
                ? new double[]{0.0, 0.0}
                : this.velocityMap.get(target.getEntityId()).average();

        double dist = mc.thePlayer.getDistanceToEntity(target);
        dist -= dist % 0.8;

        double predX = dist / 0.8 * avgMotion[0] * 0.66;
        double predZ = dist / 0.8 * avgMotion[1] * 0.66;
        double predY = 0.0;

        // Air / falling correction
        if (!target.onGround && !target.isCollidedVertically && motionY < 0.0 && target.fallDistance > 1.0F) {
            predX *= 0.15;
            predZ *= 0.15;
            predY = dist / 0.8 * motionY * 0.5;
            predY += predY * 0.98 - 0.08;
        }

        double deltaX = target.posX + predX - mc.thePlayer.posX;
        double deltaZ = target.posZ + predZ - mc.thePlayer.posZ;

        float yawDelta = yawDeltaTo(deltaX, deltaZ, currentYaw);
        float pitch = calculateBowPitch(
                target.posX + predX,
                target.posY + target.getEyeHeight() + predY,
                target.posZ + predZ,
                charge * BOW_VELOCITY_FACTOR
        );

        return new float[]{yawDelta, pitch};
    }

    /**
     * Relative yaw change (wrapped) toward target XZ, same idea as Vape c8849.
     */
    private float yawDeltaTo(double deltaX, double deltaZ, float currentYaw) {
        double yawDeg;
        if (deltaZ < 0.0 && deltaX < 0.0) {
            yawDeg = 90.0 + Math.toDegrees(Math.atan(deltaZ / deltaX));
        } else if (deltaZ < 0.0 && deltaX > 0.0) {
            yawDeg = -90.0 + Math.toDegrees(Math.atan(deltaZ / deltaX));
        } else {
            yawDeg = Math.toDegrees(-Math.atan(deltaX / deltaZ));
        }
        return MathHelper.wrapAngleTo180_float((float) yawDeg - currentYaw);
    }

    /**
     * Bow trajectory pitch solution (gravity 0.05), adapted from Vape c8446.
     * Returns absolute pitch (negative = look up).
     */
    private static float calculateBowPitch(double targetX, double targetY, double targetZ, double velocity) {
        double dx = targetX - mc.thePlayer.posX;
        double dz = targetZ - mc.thePlayer.posZ;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double dy = targetY - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());

        double v2 = velocity * velocity;
        double v4 = v2 * v2;
        double g = GRAVITY;
        double underSqrt = v4 - g * (g * horizontal * horizontal + 2.0 * dy * v2);

        if (underSqrt < 0.0 || horizontal < 1.0E-4) {
            return (float) (-Math.toDegrees(Math.atan2(dy, horizontal)));
        }

        double sqrt = Math.sqrt(underSqrt);
        double angle1 = Math.atan2(v2 + sqrt, g * horizontal);
        double angle2 = Math.atan2(v2 - sqrt, g * horizontal);
        return (float) (-Math.toDegrees(Math.min(angle1, angle2)));
    }

    private EntityLivingBase findTarget() {
        List<EntityLivingBase> candidates = new ArrayList<>();
        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (!(entity instanceof EntityLivingBase)) {
                continue;
            }
            EntityLivingBase living = (EntityLivingBase) entity;
            if (isValidTarget(living)) {
                candidates.add(living);
            }
        }

        if (candidates.isEmpty()) {
            return null;
        }

        if (this.sort.getValue() == 1) {
            candidates.sort(Comparator.comparingDouble(this::angleToEntity));
        } else {
            candidates.sort(Comparator.comparingDouble(e -> mc.thePlayer.getDistanceToEntity(e)));
        }

        return candidates.get(0);
    }

    private boolean isValidTarget(EntityLivingBase entity) {
        if (entity == null || entity == mc.thePlayer) {
            return false;
        }
        if (entity.isDead || entity.getHealth() <= 0.0F) {
            return false;
        }
        if (entity instanceof EntityPlayer) {
            if (!this.players.getValue()) {
                return false;
            }
            EntityPlayer player = (EntityPlayer) entity;
            if (this.botCheck.getValue() && TeamUtil.isBot(player)) {
                return false;
            }
            if (this.teams.getValue() && TeamUtil.isSameTeam(player)) {
                return false;
            }
            if (Myau.friendManager != null && Myau.friendManager.isFriend(player.getName())) {
                return false;
            }
        } else {
            if (!this.mobs.getValue()) {
                return false;
            }
        }

        if (!this.targetInvisibles.getValue() && entity.isInvisible()) {
            return false;
        }

        float halfFov = this.maxAngle.getValue() / 2.0F;
        if (angleToEntity(entity) > halfFov) {
            return false;
        }

        if (!this.throughWalls.getValue() && !mc.thePlayer.canEntityBeSeen(entity)) {
            return false;
        }

        return true;
    }

    private float angleToEntity(Entity entity) {
        double dx = entity.posX - mc.thePlayer.posX;
        double dz = entity.posZ - mc.thePlayer.posZ;
        float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0F;
        return Math.abs(MathHelper.wrapAngleTo180_float(yaw - mc.thePlayer.rotationYaw));
    }

    /**
     * Rolling average of recent horizontal motion samples (max 6), same idea as Vape's c238.
     */
    private static class VelocitySample {
        private final List<double[]> samples = new ArrayList<>();
        private int lastTick;

        VelocitySample(double mx, double mz) {
            samples.add(new double[]{mx, mz});
            lastTick = 0;
        }

        void add(double mx, double mz, int tick) {
            if (tick - lastTick > 5) {
                samples.clear();
            }
            lastTick = tick;
            samples.add(new double[]{mx, mz});
            if (samples.size() > 6) {
                while (samples.size() > 6) {
                    samples.remove(0);
                }
            }
        }

        double[] average() {
            if (samples.isEmpty()) {
                return new double[]{0.0, 0.0};
            }
            double sx = 0.0;
            double sz = 0.0;
            for (double[] s : samples) {
                sx += s[0];
                sz += s[1];
            }
            int n = samples.size();
            return new double[]{sx / n, sz / n};
        }
    }
}
