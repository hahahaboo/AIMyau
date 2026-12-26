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
 * <pre>
 *   Packet → Stage[delay] → PacketEvent(RECEIVE) + processPacket
 * </pre>
 * BackTrack 不改，繼續在 PacketEvent 處理。
 */
public class InboundPacketPipeline {

    public static final String STAGE_DELAY = "delay";

    private final PacketStage delayStage = new PacketStage(STAGE_DELAY);
    private final List<PacketStage> stages = Collections.singletonList(this.delayStage);

    private volatile boolean flushing = false;
    private volatile long delayTicks = 0L;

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

    public void offerToDelay(Packet<?> packet) {
        this.delayStage.offer(packet, System.currentTimeMillis());
    }

    public boolean holdInbound(Packet<?> packet) {
        this.delayStage.offer(packet, System.currentTimeMillis());
        return true;
    }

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

    /**
     * @return true = 已處理（hold 或 process），Mixin 應 cancel
     */
    public boolean handleInbound(Packet<?> packet) {
        long now = System.currentTimeMillis();

        if (this.flushing) {
            if (this.delayStage.isHolding()) {
                this.delayStage.offer(packet, now);
                return true;
            }
            processFinal(packet);
            return true;
        }

        GateDecision decision = this.delayStage.decide(packet, 0L);
        switch (decision) {
            case HOLD:
                this.delayStage.offer(packet, now);
                return true;
            case FORCE_PROCESS:
            case PASS:
            default:
                processFinal(packet);
                return true;
        }
    }

    /** Delay 未 hold 時：Event + process（對應原 Mixin else） */
    public void dispatchReceive(Packet<?> packet) {
        processFinal(packet);
    }

    public Iterator<PacketStage.TimedPacket> delayIterator() {
        return this.delayStage.iterator();
    }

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
            }
        }
    }
}
