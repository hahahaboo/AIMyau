package myau.management.pipeline;

import myau.util.PacketUtil;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.util.Vec3;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * 出站統一 Pipeline。
 * <pre>
 *   Packet → Stage[blink] → Stage[lag] → vanilla send / sendFinal
 * </pre>
 * Manager 只操控 gate；封包存在各 Stage。
 * <p>
 * {@link #handleOutbound}：若被任一台 hold 回傳 true（Mixin 應 cancel）；
 * 全部 PASS 回傳 false（交給原本 NetworkManager.sendPacket 繼續送出）。
 */
public class OutboundPacketPipeline {

    public static final String STAGE_BLINK = "blink";
    public static final String STAGE_LAG = "lag";

    private final PacketStage blinkStage = new PacketStage(STAGE_BLINK);
    private final PacketStage lagStage = new PacketStage(STAGE_LAG);
    private final List<PacketStage> stages = Arrays.asList(this.blinkStage, this.lagStage);

    private volatile boolean flushing = false;
    private volatile int lagTickDelay = 0;
    private Vec3 lastPosition = new Vec3(0.0, 0.0, 0.0);

    public PacketStage getStage(String name) {
        if (STAGE_BLINK.equals(name)) {
            return this.blinkStage;
        }
        if (STAGE_LAG.equals(name)) {
            return this.lagStage;
        }
        return null;
    }

    public void setHolding(String stageName, boolean holding) {
        PacketStage stage = getStage(stageName);
        if (stage != null) {
            stage.setHolding(holding);
        }
    }

    public boolean isHolding(String stageName) {
        PacketStage stage = getStage(stageName);
        return stage != null && stage.isHolding();
    }

    public boolean isFlushing() {
        return this.flushing;
    }

    public int getLagTickDelay() {
        return this.lagTickDelay;
    }

    public void setLagTickDelay(int delay) {
        this.lagTickDelay = Math.max(0, delay);
        this.lagStage.setHolding(this.lagTickDelay > 0);
        if (this.lagTickDelay <= 0) {
            flushStage(STAGE_LAG);
        }
    }

    public Vec3 getLastPosition() {
        return this.lastPosition;
    }

    public void setLastPosition(Vec3 pos) {
        if (pos != null) {
            this.lastPosition = pos;
        }
    }

    public void updateLastPositionFromPacket(Packet<?> packet) {
        if (packet instanceof C03PacketPlayer) {
            C03PacketPlayer c03 = (C03PacketPlayer) packet;
            if (c03.isMoving()) {
                this.lastPosition = new Vec3(c03.getPositionX(), c03.getPositionY(), c03.getPositionZ());
            }
        }
    }

    public void flushStage(String stageName) {
        PacketStage stage = getStage(stageName);
        if (stage == null) {
            return;
        }
        this.flushing = true;
        try {
            stage.drainTo(tp -> passToNext(stage, tp));
        } finally {
            this.flushing = false;
        }
    }

    public void flushAll() {
        this.flushing = true;
        try {
            for (PacketStage stage : this.stages) {
                stage.setHolding(false);
                stage.drainTo(tp -> sendFinal(tp.packet));
            }
            this.lagTickDelay = 0;
        } finally {
            this.flushing = false;
        }
    }

    /** 每 tick：tickAge++ 後釋放到期封包 */
    public void onLagTick() {
        if (!this.lagStage.isEmpty()) {
            Iterator<PacketStage.TimedPacket> it = this.lagStage.iterator();
            while (it.hasNext()) {
                it.next().tickAge++;
            }
        }
        flushLagDue();
    }

    /** 只釋放到期、不遞增（對應原 handlePacket 開頭的 flushQueue） */
    public void flushLagDue() {
        if (this.lagStage.isEmpty()) {
            return;
        }
        this.flushing = true;
        try {
            while (!this.lagStage.isEmpty()) {
                PacketStage.TimedPacket head = this.lagStage.peek();
                if (head == null) {
                    break;
                }
                if (this.lagTickDelay > 0 && head.tickAge <= this.lagTickDelay) {
                    break;
                }
                this.lagStage.poll();
                sendFinal(head.packet);
            }
        } finally {
            this.flushing = false;
        }
    }

    public long countBlinkMovementPackets() {
        long count = 0L;
        Iterator<PacketStage.TimedPacket> it = this.blinkStage.iterator();
        while (it.hasNext()) {
            if (it.next().packet instanceof C03PacketPlayer) {
                count++;
            }
        }
        return count;
    }

    public int blinkQueueSize() {
        return this.blinkStage.size();
    }

    public int lagQueueSize() {
        return this.lagStage.size();
    }

    public boolean isBlinkQueueEmpty() {
        return this.blinkStage.isEmpty();
    }

    public boolean isLagQueueEmpty() {
        return this.lagStage.isEmpty();
    }

    public void offerToStage(String stageName, Packet<?> packet) {
        PacketStage stage = getStage(stageName);
        if (stage != null) {
            stage.offer(packet, System.currentTimeMillis());
        }
    }

    /**
     * @return true = 已 hold，Mixin 應 cancel；
     *         false = 全部 PASS，交給 vanilla sendPacket。
     */
    public boolean handleOutbound(Packet<?> packet) {
        long now = System.currentTimeMillis();

        if (this.flushing) {
            if (this.blinkStage.isHolding()) {
                this.blinkStage.offer(packet, now);
                return true;
            }
            if (this.lagStage.isHolding() || this.lagTickDelay > 0) {
                this.lagStage.offer(packet, now);
                return true;
            }
            return false;
        }

        return enterStage(0, packet, now);
    }

    private boolean enterStage(int index, Packet<?> packet, long receiveAt) {
        if (index >= this.stages.size()) {
            updateLastPositionFromPacket(packet);
            return false;
        }

        PacketStage stage = this.stages.get(index);
        long ageMs = System.currentTimeMillis() - receiveAt;
        GateDecision decision = stage.decide(packet, ageMs);

        // 與原 BlinkManager.offerPacket 一致：佇列空時不 hold ConfirmTransaction
        if (decision == GateDecision.HOLD
                && stage == this.blinkStage
                && stage.isEmpty()
                && packet instanceof net.minecraft.network.play.client.C0FPacketConfirmTransaction) {
            decision = GateDecision.PASS;
        }

        switch (decision) {
            case HOLD:
                stage.offer(packet, receiveAt);
                return true;
            case FORCE_PROCESS:
                sendFinal(packet);
                return true;
            case PASS:
            default:
                return enterStage(index + 1, packet, receiveAt);
        }
    }

    private void passToNext(PacketStage current, PacketStage.TimedPacket tp) {
        int idx = this.stages.indexOf(current);
        if (idx < 0) {
            sendFinal(tp.packet);
            return;
        }
        int next = idx + 1;
        if (next >= this.stages.size()) {
            sendFinal(tp.packet);
            return;
        }
        PacketStage nextStage = this.stages.get(next);
        long ageMs = System.currentTimeMillis() - tp.receiveAt;
        GateDecision decision = nextStage.decide(tp.packet, ageMs);
        switch (decision) {
            case HOLD:
                nextStage.offer(tp);
                break;
            case FORCE_PROCESS:
                sendFinal(tp.packet);
                break;
            case PASS:
            default:
                passToNext(nextStage, tp);
                break;
        }
    }

    private void sendFinal(Packet<?> packet) {
        updateLastPositionFromPacket(packet);
        PacketUtil.sendPacketNoEvent(packet);
    }
}
