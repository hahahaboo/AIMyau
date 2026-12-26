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
 * <p>
 * 順序：
 * <pre>
 *   Packet 進入
 *     → Stage[blink]  （BlinkManager 操控 gate）
 *     → Stage[lag]    （LagManager 操控 gate / tick 延遲）
 *     → 真正 send
 * </pre>
 * <p>
 * 封包只存在各 Stage 佇列；Manager 只呼叫 setHolding / flushStage / 等 public 操控方法。
 * 設計上可讓 BlinkManager、LagManager 的既有 public API 行為保持不變（由 Manager 轉呼叫本類）。
 */
public class OutboundPacketPipeline {

    public static final String STAGE_BLINK = "blink";
    public static final String STAGE_LAG = "lag";

    private final PacketStage blinkStage = new PacketStage(STAGE_BLINK);
    private final PacketStage lagStage = new PacketStage(STAGE_LAG);
    private final List<PacketStage> stages = Arrays.asList(this.blinkStage, this.lagStage);

    /** 釋放進行中：新進封包改排隊，避免插到正在 flush 的舊封包前面 */
    private volatile boolean flushing = false;

    /** Lag 目前設定的 tick 延遲上限（對應 LagManager.tickDelay） */
    private volatile int lagTickDelay = 0;

    /** 最後一個有移動的 C03 位置（對應 LagManager.lastPosition） */
    private Vec3 lastPosition = new Vec3(0.0, 0.0, 0.0);

    // =========================================================================
    // Manager 操控介面（保留既有功能所需）
    // =========================================================================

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

    /**
     * 對應 LagManager.setDelay(int)。
     * delay &gt; 0 → lag gate hold；delay &lt;= 0 → 關閉 hold 並 flush lag stage。
     */
    public void setLagTickDelay(int delay) {
        this.lagTickDelay = delay;
        this.lagStage.setHolding(delay > 0);
        if (delay <= 0) {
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

    /**
     * 釋放指定 Stage：佇列內封包依 FIFO 傳給下一個 Stage（或最終 send）。
     * 後面 Stage 若仍 hold，會再接住 → 跨 Stage 維持順序。
     */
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

    /**
     * 一次清空並送出所有 Stage（斷線 / 死亡等）。
     * 對應各 Manager 在 login / death 時的 setBlinkState(false) / setDelay(0) 行為。
     */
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

    /**
     * Lag 每個 tick：所有 lag 佇列內封包 tickAge++，再嘗試釋放已到期的（從 head 開始，FIFO）。
     * 對應原本 LagManager.incrementDelays + flushQueue。
     */
    public void onLagTick() {
        if (this.lagStage.isEmpty()) {
            return;
        }
        // 遞增
        Iterator<PacketStage.TimedPacket> it = this.lagStage.iterator();
        while (it.hasNext()) {
            PacketStage.TimedPacket tp = it.next();
            tp.tickAge++;
        }
        // 從 head 釋放已超過 tickDelay 的
        this.flushing = true;
        try {
            while (!this.lagStage.isEmpty()) {
                PacketStage.TimedPacket head = this.lagStage.peek();
                if (head == null) {
                    break;
                }
                // 與原版邏輯一致：tickDelay > 0 且 delay <= tickDelay → 還要再等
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

    /**
     * 供 BlinkManager.countMovement() 使用：統計 blink stage 內 C03 數量。
     */
    public long countBlinkMovementPackets() {
        long count = 0L;
        Iterator<PacketStage.TimedPacket> it = this.blinkStage.iterator();
        while (it.hasNext()) {
            PacketStage.TimedPacket tp = it.next();
            if (tp.packet instanceof C03PacketPlayer) {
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

    // =========================================================================
    // Mixin 入口：新出站封包
    // =========================================================================

    /**
     * @return true 表示 Pipeline 已接手（hold 或已送出），呼叫端應 cancel 原本 send
     */
    public boolean handleOutbound(Packet<?> packet) {
        long now = System.currentTimeMillis();

        if (this.flushing) {
            // 釋放期間：新封包排到第一個仍在 hold 的 Stage，避免插隊
            if (this.blinkStage.isHolding()) {
                this.blinkStage.offer(packet, now);
                return true;
            }
            if (this.lagStage.isHolding() || this.lagTickDelay > 0) {
                this.lagStage.offer(packet, now);
                return true;
            }
            sendFinal(packet);
            return true;
        }

        return enterStage(0, packet, now);
    }

    // =========================================================================
    // 內部
    // =========================================================================

    private boolean enterStage(int index, Packet<?> packet, long receiveAt) {
        if (index >= this.stages.size()) {
            sendFinal(packet);
            return true;
        }

        PacketStage stage = this.stages.get(index);
        long ageMs = System.currentTimeMillis() - receiveAt;
        GateDecision decision = stage.decide(packet, ageMs);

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
        // 帶著同一個 TimedPacket 進入下一 Stage（保留 receiveAt / tickAge）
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
                // 再往後
                passToNext(nextStage, tp);
                break;
        }
    }

    private void sendFinal(Packet<?> packet) {
        if (packet instanceof C03PacketPlayer) {
            C03PacketPlayer c03 = (C03PacketPlayer) packet;
            if (c03.isMoving()) {
                this.lastPosition = new Vec3(c03.getPositionX(), c03.getPositionY(), c03.getPositionZ());
            }
        }
        PacketUtil.sendPacketNoEvent(packet);
    }
}
