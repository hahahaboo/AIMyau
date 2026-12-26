package myau.management.pipeline;

import myau.event.EventManager;
import myau.event.types.EventType;
import myau.events.PacketEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Packet;
import net.minecraft.network.play.INetHandlerPlayClient;

import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * 入站統一 Pipeline。
 * <p>
 * 順序：
 * <pre>
 *   Packet 進入
 *     → Stage[delay]   （DelayManager 操控 gate）
 *     → 通過後 fire PacketEvent(RECEIVE) + process
 *       （BackTrack 等模組維持走 PacketEvent，不改 Module）
 * </pre>
 * <p>
 * 刻意不把 BackTrack 做成 Stage：依需求讓 BackTrack 繼續在 PacketEvent 處理。
 * 封包只存在 Delay Stage；DelayManager 只操控 gate / flush。
 */
public class InboundPacketPipeline {

    public static final String STAGE_DELAY = "delay";

    private final PacketStage delayStage = new PacketStage(STAGE_DELAY);
    private final List<PacketStage> stages = Collections.singletonList(this.delayStage);

    private volatile boolean flushing = false;

    /** 對應 DelayManager.delay（tick 計數） */
    private volatile long delayTicks = 0L;

    // =========================================================================
    // Manager 操控介面
    // =========================================================================

    public PacketStage getStage(String name) {
        if (STAGE_DELAY.equals(name)) {
            return this.delayStage;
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

    public long getDelayTicks() {
        return this.delayTicks;
    }

    public void setDelayTicks(long ticks) {
        this.delayTicks = ticks;
    }

    public void incrementDelayTicks() {
        if (this.delayStage.isHolding()) {
            this.delayTicks++;
        }
    }

    public void resetDelayTicks() {
        this.delayTicks = 0L;
    }

    public int delayQueueSize() {
        return this.delayStage.size();
    }

    public boolean isDelayQueueEmpty() {
        return this.delayStage.isEmpty();
    }

    /**
     * 釋放 Delay Stage：佇列內封包依 FIFO 往後傳（fire event + process）。
     * 對應 DelayManager.setDelayState(false, …) 的 drain 行為。
     */
    public void flushStage(String stageName) {
        PacketStage stage = getStage(stageName);
        if (stage == null) {
            return;
        }
        this.flushing = true;
        try {
            stage.drainTo(tp -> processFinal(tp.packet));
        } finally {
            this.flushing = false;
        }
    }

    /** 斷線 / 死亡等：清空並處理所有 hold 中的入站封包 */
    public void flushAll() {
        this.flushing = true;
        try {
            this.delayStage.setHolding(false);
            this.delayStage.drainTo(tp -> processFinal(tp.packet));
            this.delayTicks = 0L;
        } finally {
            this.flushing = false;
        }
    }

    // =========================================================================
    // Mixin 入口：新入站封包
    // =========================================================================

    /**
     * @return true 表示 Pipeline 已 hold（或已在 flushing 路徑處理），呼叫端應 cancel
     *         false 表示未 hold，呼叫端可走原本邏輯（但建議仍由本方法統一 processFinal）
     * <p>
     * 實際建議 Mixin：若 return true → cancel；若 false → 仍應視為已處理並 cancel，
     * 因為 PASS 時本方法會直接 processFinal。為簡化，本實作 PASS 也回 true（已處理）。
     */
    public boolean handleInbound(Packet<?> packet) {
        long now = System.currentTimeMillis();

        if (this.flushing) {
            // 釋放期間新封包進 delay 佇列尾端，避免插到正在釋放的舊封包前
            if (this.delayStage.isHolding()) {
                this.delayStage.offer(packet, now);
                return true;
            }
            processFinal(packet);
            return true;
        }

        return enterDelay(packet, now);
    }

    // =========================================================================
    // 內部
    // =========================================================================

    private boolean enterDelay(Packet<?> packet, long receiveAt) {
        long ageMs = System.currentTimeMillis() - receiveAt;
        GateDecision decision = this.delayStage.decide(packet, ageMs);

        switch (decision) {
            case HOLD:
                this.delayStage.offer(packet, receiveAt);
                return true;
            case FORCE_PROCESS:
                processFinal(packet);
                return true;
            case PASS:
            default:
                processFinal(packet);
                return true;
        }
    }

    /**
     * 最終處理：先 fire PacketEvent(RECEIVE)，讓 BackTrack 等模組維持原有邏輯；
     * 若未被 cancel，再 processPacket。
     */
    @SuppressWarnings("unchecked")
    private void processFinal(Packet<?> packet) {
        PacketEvent event = new PacketEvent(EventType.RECEIVE, packet);
        EventManager.call(event);
        if (event.isCancelled()) {
            return;
        }
        if (Minecraft.getMinecraft().getNetHandler() != null) {
            try {
                ((Packet<INetHandlerPlayClient>) packet)
                        .processPacket(Minecraft.getMinecraft().getNetHandler());
            } catch (Exception ignored) {
                // 與多數 client 一樣：異常不讓整條 pipeline 崩掉
            }
        }
    }

    /** 供除錯或與舊 Deque 行為對齊時掃過佇列 */
    public Iterator<PacketStage.TimedPacket> delayIterator() {
        return this.delayStage.iterator();
    }
}
