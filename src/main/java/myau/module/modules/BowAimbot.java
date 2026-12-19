package myau.module.modules;

import myau.event.EventTarget;
import myau.event.types.EventType;
import myau.events.MoveInputEvent;
import myau.events.UpdateEvent;
import myau.management.RotationState;
import myau.module.Category;
import myau.module.Module;
import myau.property.properties.BooleanProperty;
import myau.property.properties.FloatProperty;
import myau.util.MoveUtil;
import myau.util.RotationUtil;
import myau.util.TeamUtil;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemBow;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;

/**
 * Adapted from Yuri BowAimbotModule for AIMyau (Forge 1.8.9).
 * Aims bow at FOV-nearest valid enemy while drawing.
 * Reselects target every tick by current FOV.
 * Supports silent rotation + move-fix.
 */
public class BowAimbot extends Module {

    private static final int MAX_TICKS = 120;
    private static final double UNREACHED = -1.0E9;
    private static final int ROTATION_PRIORITY = 2;
    private static final int MAX_PREDICTION_ITERATIONS = 10;
    private static final double PREDICTION_EPSILON = 0.001;
    private static final double PREDICTION_DAMPING = 0.75;
    private static final double PLAYER_GRAVITY = 0.08;
    private static final double PLAYER_VERTICAL_DRAG = 0.98;
    private static final double PLAYER_ZERO_THRESHOLD = 0.005;

    public final FloatProperty range = new FloatProperty("range", 40.0F, 5.0F, 100.0F);
    public final BooleanProperty throughWalls = new BooleanProperty("through-walls", true);
    public final BooleanProperty predict = new BooleanProperty("predict", true);
    public final BooleanProperty moveFix = new BooleanProperty("move-fix", true);
    public final BooleanProperty botCheck = new BooleanProperty("bot-check", true);
    public final BooleanProperty teams = new BooleanProperty("teams", true);

    private EntityPlayer target;
    private float[] heldRots;
    private boolean aiming;

    public BowAimbot() {
        super("BowAimbot", "Aims your bow at the nearest enemy while drawing", Category.COMBAT, 0, false, false);
    }

    @Override
    public void onEnabled() {
        target = null;
        heldRots = null;
        aiming = false;
    }

    @Override
    public void onDisabled() {
        target = null;
        heldRots = null;
        aiming = false;
    }

    @EventTarget
    public void onUpdate(UpdateEvent event) {
        if (!this.isEnabled() || event.getType() != EventType.PRE) {
            return;
        }
        if (mc.thePlayer == null || mc.theWorld == null) {
            clearAim();
            return;
        }

        double speed = arrowSpeed();
        if (speed <= 0.0) {
            clearAim();
            return;
        }

        // 每 tick 依當前 FOV 重選
        target = acquire(speed);
        if (target == null) {
            clearAim();
            return;
        }

        double[] angles = solve(target, speed);
        if (angles == null) {
            clearAim();
            return;
        }

        float yaw = (float) angles[0];
        float pitch = MathHelper.clamp_float((float) angles[1], -90.0f, 90.0f);
        heldRots = new float[]{yaw, pitch};
        aiming = true;

        // 伺服器旋轉（packet）
        event.setRotation(yaw, pitch, ROTATION_PRIORITY);

        // silent + move-fix：用 setPervRotation 讓移動對齊 server yaw
        if (this.moveFix.getValue()) {
            event.setPervRotation(yaw, ROTATION_PRIORITY);
        }
    }

    @EventTarget
    public void onMove(MoveInputEvent event) {
        if (!this.isEnabled() || !this.moveFix.getValue() || !this.aiming) {
            return;
        }
        if (heldRots == null || !MoveUtil.isForwardPressed()) {
            return;
        }
        // 對齊 KillAura SILENT / AutoProjectile：silent 旋轉時修正 strafe
        if (RotationState.isActived()) {
            MoveUtil.fixStrafe(RotationState.getSmoothedYaw());
        } else {
            MoveUtil.fixStrafe(heldRots[0]);
        }
    }

    private void clearAim() {
        target = null;
        heldRots = null;
        aiming = false;
    }

    private boolean isValid(EntityPlayer player) {
        if (player == null || player == mc.thePlayer || player.isDead || player.getHealth() <= 0.0f || player.isInvisible()) {
            return false;
        }
        if (!mc.theWorld.playerEntities.contains(player)) {
            return false;
        }
        if (TeamUtil.isFriend(player)) {
            return false;
        }
        if (this.botCheck.getValue() && TeamUtil.isBot(player)) {
            return false;
        }
        if (this.teams.getValue() && TeamUtil.isSameTeam(player)) {
            return false;
        }
        return mc.thePlayer.getDistanceToEntity(player) <= this.range.getValue();
    }

    private EntityPlayer acquire(double speed) {
        EntityPlayer best = null;
        float bestFov = Float.MAX_VALUE;

        for (EntityPlayer player : mc.theWorld.playerEntities) {
            if (!isValid(player)) {
                continue;
            }
            if (solve(player, speed) == null) {
                continue;
            }

            float fov = RotationUtil.angleToEntity(player);
            if (fov >= bestFov) {
                continue;
            }

            best = player;
            bestFov = fov;
        }

        return best;
    }

    private double arrowSpeed() {
        ItemStack held = mc.thePlayer.getHeldItem();
        if (held == null || !(held.getItem() instanceof ItemBow) || !mc.thePlayer.isUsingItem()) {
            return 0.0;
        }

        float charge = mc.thePlayer.getItemInUseDuration() / 20.0f;
        charge = (charge * charge + charge * 2.0f) / 3.0f;

        if (charge < 0.1f) {
            return 0.0;
        }
        if (charge > 1.0f) {
            charge = 1.0f;
        }

        return charge * 3.0;
    }
    
    private double[] solve(EntityLivingBase entity, double speed) {
        // 先計算玩家目前位置的瞄準結果
        double[] result = solveFor(center(entity, 0.0), speed);

        if (result == null) {
            return null;
        }

        // 關閉 Predict 時，維持原本行為
        if (!this.predict.getValue()) {
            return result;
        }

        // 初始飛行時間
        double estimatedTicks = result[2];

        for (int i = 0; i < MAX_PREDICTION_ITERATIONS; i++) {

            // 根據目前預測的飛行時間，預測目標位置
            Vec3 predictedPosition = center(entity, estimatedTicks);

            // 使用新位置重新計算箭矢軌跡
            double[] next = solveFor(predictedPosition, speed);

            // 新預測無效時，保留最後有效結果
            if (next == null) {
                break;
            }

            // 比較新舊飛行時間
            double timeDiff = Math.abs(next[2] - estimatedTicks);

            // 更新有效瞄準結果
            result = next;

            // 判斷是否收斂
            if (timeDiff < PREDICTION_EPSILON) {
                break;
            }

            // 使用阻尼，降低預測時間來回震盪的可能性
            estimatedTicks +=
                    (next[2] - estimatedTicks) * PREDICTION_DAMPING;
        }

        return result;
    }

    private Vec3 center(EntityLivingBase entity, double ticks) {
        AxisAlignedBB box = entity.getEntityBoundingBox();

        double dx = (entity.posX - entity.lastTickPosX) * ticks;
        double dz = (entity.posZ - entity.lastTickPosZ) * ticks;
        double dy = predictVerticalDisplacement(entity, ticks);

        return new Vec3(
                (box.minX + box.maxX) / 2.0 + dx,
                (box.minY + box.maxY) / 2.0 + dy,
                (box.minZ + box.maxZ) / 2.0 + dz
        );
    }

    /**
     * Predicts vertical movement using the 1.8.9-style gravity/drag formula
     * and clips movement against the current world's block collision boxes.
     *
     * This is a vertical-only approximation: future horizontal movement,
     * moving entities, liquids, ladders and other special movement states
     * are not simulated.
     */
    private double predictVerticalDisplacement(EntityLivingBase entity, double ticks) {
        if (ticks <= 0.0) {
            return 0.0;
        }

        if (entity.onGround && entity.motionY <= 0.0) {
            return 0.0;
        }

        AxisAlignedBB box = entity.getEntityBoundingBox();

        double velocityY = entity.motionY;
        double displacementY = 0.0;

        int wholeTicks = (int) Math.floor(ticks);
        double partialTick = ticks - wholeTicks;
        boolean hitGround = false;

        // Simulate complete ticks.
        for (int i = 0; i < wholeTicks; i++) {
            if (Math.abs(velocityY) < PLAYER_ZERO_THRESHOLD) {
                velocityY = 0.0;
            }

            velocityY = (velocityY - PLAYER_GRAVITY)
                    * PLAYER_VERTICAL_DRAG;

            double requestedY = velocityY;
            double actualY = clipVerticalMotion(entity, box, requestedY);

            displacementY += actualY;
            box = box.offset(0.0, actualY, 0.0);

            // Stop the prediction after landing.
            if (requestedY < 0.0 && actualY != requestedY) {
                hitGround = true;
                break;
            }

            // A ceiling collision cancels upward velocity.
            if (requestedY > 0.0 && actualY != requestedY) {
                velocityY = 0.0;
            }
        }

        // Interpolate the remaining fraction of a tick unless grounded.
        if (partialTick > 0.0 && !hitGround) {
            if (Math.abs(velocityY) < PLAYER_ZERO_THRESHOLD) {
                velocityY = 0.0;
            }

            velocityY = (velocityY - PLAYER_GRAVITY)
                    * PLAYER_VERTICAL_DRAG;

            double requestedY = velocityY * partialTick;
            double actualY = clipVerticalMotion(entity, box, requestedY);

            displacementY += actualY;
        }

        return displacementY;
    }

    /**
     * Clips a requested vertical offset against block collision boxes.
     */
    private double clipVerticalMotion(
            EntityLivingBase entity,
            AxisAlignedBB box,
            double motionY
    ) {
        if (motionY == 0.0) {
            return 0.0;
        }

        AxisAlignedBB sweptBox = box.addCoord(0.0, motionY, 0.0);
        double clippedY = motionY;

        for (AxisAlignedBB collision :
                mc.theWorld.getCollidingBoundingBoxes(entity, sweptBox)) {

            if (motionY < 0.0 && box.minY >= collision.maxY) {
                clippedY = Math.max(
                        clippedY,
                        collision.maxY - box.minY
                );
            } else if (motionY > 0.0 && box.maxY <= collision.minY) {
                clippedY = Math.min(
                        clippedY,
                        collision.minY - box.maxY
                );
            }
        }

        return clippedY;
    }

    private double[] solveFor(Vec3 goal, double speed) {
        Vec3 eyes = mc.thePlayer.getPositionEyes(1.0f);

        double yaw = Math.toDegrees(Math.atan2(goal.zCoord - eyes.zCoord, goal.xCoord - eyes.xCoord)) - 90.0;
        double startX = eyes.xCoord;
        double startZ = eyes.zCoord;

        for (int i = 0; i < 3; i++) {
            double yawRad = Math.toRadians(yaw);
            startX = eyes.xCoord - Math.cos(yawRad) * 0.16;
            startZ = eyes.zCoord - Math.sin(yawRad) * 0.16;
            yaw = Math.toDegrees(Math.atan2(goal.zCoord - startZ, goal.xCoord - startX)) - 90.0;
        }

        double yawRad = Math.toRadians(yaw);
        startX = eyes.xCoord - Math.cos(yawRad) * 0.16;
        startZ = eyes.zCoord - Math.sin(yawRad) * 0.16;

        double startY = eyes.yCoord - 0.1;
        double dirX = -Math.sin(yawRad);
        double dirZ = Math.cos(yawRad);
        double hDist = (goal.xCoord - startX) * dirX + (goal.zCoord - startZ) * dirZ;

        if (hDist < 0.5) {
            return null;
        }

        double prevPitch = 90.0;
        double prevError = trajectory(prevPitch, speed, hDist, startY, goal.yCoord)[0];

        for (double pitch = 89.0; pitch >= -90.0; pitch -= 1.0) {
            double[] current = trajectory(pitch, speed, hDist, startY, goal.yCoord);

            if (prevError < 0.0 && current[0] >= 0.0) {
                double low = pitch;
                double high = prevPitch;
                double ticks = current[1];

                for (int i = 0; i < 24; i++) {
                    double mid = (low + high) / 2.0;
                    double[] sample = trajectory(mid, speed, hDist, startY, goal.yCoord);
                    if (sample[0] >= 0.0) {
                        low = mid;
                        ticks = sample[1];
                    } else {
                        high = mid;
                    }
                }

                if (!this.throughWalls.getValue() && mc.theWorld.rayTraceBlocks(eyes, goal, false, true, false) != null) {
                    return null;
                }

                return new double[]{yaw, low, ticks};
            }

            prevPitch = pitch;
            prevError = current[0];
        }

        return null;
    }

    private double[] trajectory(double pitch, double speed, double hDist, double startY, double goalY) {
        double pitchRad = Math.toRadians(pitch);
        double hv = Math.cos(pitchRad) * speed;
        double vy = -Math.sin(pitchRad) * speed;
        double h = 0.0;
        double y = startY;

        for (int tick = 1; tick <= MAX_TICKS; tick++) {
            double prevH = h;
            double prevY = y;

            h += hv;
            y += vy;

            hv *= 0.99;
            vy *= 0.99;
            vy -= 0.05;

            if (h >= hDist) {
                double t = (hDist - prevH) / (h - prevH);
                double yAt = prevY + (y - prevY) * t;
                return new double[]{yAt - goalY, tick - 1 + t};
            }

            if (y < goalY - 40.0 && vy < 0.0) {
                break;
            }
        }

        return new double[]{UNREACHED, 0.0};
    }

    @Override
    public String[] getSuffix() {
        return new String[]{String.format("%.0f", this.range.getValue())};
    }
}
