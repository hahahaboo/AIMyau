package myau.management.pipeline;

import net.minecraft.network.Packet;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.function.BiFunction;

/**
 * 一個 Stage = 一個 FIFO list + 一個 gate。
 * <p>
 * Manager / Module 不存放封包，只透過 {@link #setHolding(boolean)}、
 * {@link #setController(BiFunction)}、{@link #flush} 等操控本 Stage。
 */
public class PacketStage {

    public final String name;

    /** FIFO：offerLast / pollFirst */
    private final Deque<TimedPacket> queue = new ArrayDeque<TimedPacket>();

    /** 簡單開關：true 時預設 HOLD（若無 controller） */
    private volatile boolean holding = false;

    /**
     * 細緻決策器（可選）。
     * 參數：(packet, ageMs) → GateDecision
     * 若非 null，優先於 {@link #holding}。
     */
    private volatile BiFunction<Packet<?>, Long, GateDecision> controller = null;

    public PacketStage(String name) {
        this.name = name;
    }

    // -------------------------------------------------------------------------
    // Gate 操控（給 Manager / Module 呼叫）
    // -------------------------------------------------------------------------

    public void setHolding(boolean holding) {
        this.holding = holding;
    }

    public boolean isHolding() {
        return this.holding;
    }

    public void setController(BiFunction<Packet<?>, Long, GateDecision> controller) {
        this.controller = controller;
    }

    public BiFunction<Packet<?>, Long, GateDecision> getController() {
        return this.controller;
    }

    /**
     * 對「新進」或「正在往後傳」的封包做決策。
     *
     * @param ageMs 從進入 Pipeline 起算的毫秒數（新封包通常為 0）
     */
    public GateDecision decide(Packet<?> packet, long ageMs) {
        BiFunction<Packet<?>, Long, GateDecision> c = this.controller;
        if (c != null) {
            GateDecision d = c.apply(packet, Long.valueOf(ageMs));
            return d != null ? d : GateDecision.PASS;
        }
        return this.holding ? GateDecision.HOLD : GateDecision.PASS;
    }

    // -------------------------------------------------------------------------
    // 佇列操作（僅 Pipeline 內部使用；Manager 不應直接塞封包）
    // -------------------------------------------------------------------------

    public void offer(Packet<?> packet, long receiveAt) {
        this.queue.offerLast(new TimedPacket(packet, receiveAt));
    }

    public void offer(TimedPacket timed) {
        if (timed != null) {
            this.queue.offerLast(timed);
        }
    }

    public TimedPacket peek() {
        return this.queue.peekFirst();
    }

    public TimedPacket poll() {
        return this.queue.pollFirst();
    }

    public boolean isEmpty() {
        return this.queue.isEmpty();
    }

    public int size() {
        return this.queue.size();
    }

    public void clear() {
        this.queue.clear();
    }

    /**
     * 只讀迭代（例如 countMovement 需要掃過目前 hold 的封包類型）。
     * 呼叫端不應在迭代中修改佇列。
     */
    public Iterator<TimedPacket> iterator() {
        return this.queue.iterator();
    }

    /**
     * 將本 Stage 內所有封包依 FIFO 取出並交給 consumer。
     * 用於 flush；consumer 負責決定傳給下一 Stage 或最終處理。
     */
    public void drainTo(java.util.function.Consumer<TimedPacket> consumer) {
        while (!this.queue.isEmpty()) {
            TimedPacket tp = this.queue.pollFirst();
            if (tp != null) {
                consumer.accept(tp);
            }
        }
    }

    // -------------------------------------------------------------------------
    // TimedPacket
    // -------------------------------------------------------------------------

    public static final class TimedPacket {
        public final Packet<?> packet;
        /** 進入 Pipeline（或本 Stage）的時間戳 ms */
        public final long receiveAt;
        /**
         * Lag 用：經過幾個 tick（由 LagManager 的 tick 邏輯遞增）。
         * 其他 Stage 可忽略。
         */
        public int tickAge;

        public TimedPacket(Packet<?> packet, long receiveAt) {
            this.packet = packet;
            this.receiveAt = receiveAt;
            this.tickAge = 0;
        }
    }
}
