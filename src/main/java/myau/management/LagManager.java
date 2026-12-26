package myau.management;

import myau.Myau;
import myau.event.EventTarget;
import myau.event.types.EventType;
import myau.events.PacketEvent;
import myau.events.TickEvent;
import myau.management.pipeline.OutboundPacketPipeline;
import myau.util.PacketUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Packet;
import net.minecraft.network.handshake.client.C00Handshake;
import net.minecraft.network.login.client.C00PacketLoginStart;
import net.minecraft.network.login.client.C01PacketEncryptionResponse;
import net.minecraft.network.play.client.C00PacketKeepAlive;
import net.minecraft.network.play.client.C01PacketChatMessage;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.status.client.C00PacketServerQuery;
import net.minecraft.network.status.client.C01PacketPing;
import net.minecraft.util.Vec3;

import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * LagManager — public API 完全保留（含 LagPacket、packetQueue）。
 * 實際 hold / tick 釋放由 OutboundPacketPipeline lag Stage 負責。
 */
public class LagManager {
    private static final Minecraft mc = Minecraft.getMinecraft();
    /** 相容用鏡像；實際佇列在 outbound pipeline lag stage */
    public final Deque<LagPacket> packetQueue;
    private int tickDelay;
    private boolean flushing;
    private Vec3 lastPosition;

    public LagManager() {
        this.packetQueue = new ConcurrentLinkedDeque<>();
        this.tickDelay = 0;
        this.flushing = false;
        this.lastPosition = new Vec3(0.0, 0.0, 0.0);
    }

    /**
     * 保留原語意：先 flush 到期，再決定是否 hold。
     * Mixin 主要走 outboundPipeline.handleOutbound；此方法供直接呼叫相容。
     */
    public boolean handlePacket(Packet<?> packet) {
        if (Myau.outboundPipeline != null) {
            Myau.outboundPipeline.flushLagDue();
        } else {
            flushQueue();
        }

        if (packet instanceof C00PacketKeepAlive || packet instanceof C01PacketChatMessage) {
            return false;
        } else if ((long) this.tickDelay > 0L) {
            if (Myau.outboundPipeline != null) {
                Myau.outboundPipeline.offerToStage(OutboundPacketPipeline.STAGE_LAG, packet);
            }
            this.packetQueue.offer(new LagPacket(packet));
            return true;
        } else {
            if (packet instanceof C03PacketPlayer) {
                C03PacketPlayer c03 = (C03PacketPlayer) packet;
                if (c03.isMoving()) {
                    this.lastPosition = new Vec3(c03.getPositionX(), c03.getPositionY(), c03.getPositionZ());
                    if (Myau.outboundPipeline != null) {
                        Myau.outboundPipeline.setLastPosition(this.lastPosition);
                    }
                }
            }
            return false;
        }
    }

    public void setDelay(int delay) {
        this.tickDelay = delay;
        if (Myau.outboundPipeline != null) {
            Myau.outboundPipeline.setLagTickDelay(delay);
        }
        if (delay <= 0) {
            this.packetQueue.clear();
        }
    }

    public Vec3 getLastPosition() {
        if (Myau.outboundPipeline != null) {
            return Myau.outboundPipeline.getLastPosition();
        }
        return this.lastPosition;
    }

    public boolean isFlushing() {
        if (Myau.outboundPipeline != null) {
            return Myau.outboundPipeline.isFlushing();
        }
        return this.flushing;
    }

    @EventTarget
    public void onTick(TickEvent event) {
        if (event.getType() == EventType.POST) {
            if (mc.thePlayer != null && mc.thePlayer.isDead) {
                this.setDelay(0);
            }
            if (Myau.outboundPipeline != null) {
                Myau.outboundPipeline.onLagTick();
                this.lastPosition = Myau.outboundPipeline.getLastPosition();
            } else {
                incrementDelays();
                flushQueue();
            }
            if (this.tickDelay <= 0) {
                this.packetQueue.clear();
            }
        }
    }

    @EventTarget
    public void onPacket(PacketEvent event) {
        if (event.getPacket() instanceof C00Handshake
                || event.getPacket() instanceof C00PacketLoginStart
                || event.getPacket() instanceof C00PacketServerQuery
                || event.getPacket() instanceof C01PacketPing
                || event.getPacket() instanceof C01PacketEncryptionResponse) {
            this.setDelay(0);
        }
    }

    private void flushQueue() {
        if (mc.getNetHandler() == null) {
            this.packetQueue.clear();
        } else {
            for (this.flushing = true; !this.packetQueue.isEmpty(); this.packetQueue.poll()) {
                LagPacket lagPacket = this.packetQueue.peek();
                if (lagPacket == null) {
                    break;
                }
                if (this.tickDelay > 0 && lagPacket.delay <= this.tickDelay) {
                    break;
                }
                PacketUtil.sendPacketNoEvent(lagPacket.packet);
                if (lagPacket.packet instanceof C03PacketPlayer) {
                    C03PacketPlayer c03 = (C03PacketPlayer) lagPacket.packet;
                    if (c03.isMoving()) {
                        this.lastPosition = new Vec3(c03.getPositionX(), c03.getPositionY(), c03.getPositionZ());
                    }
                }
            }
            this.flushing = false;
        }
    }

    private void incrementDelays() {
        this.packetQueue.forEach(z -> z.delay++);
    }

    public static class LagPacket {
        public final Packet<?> packet;
        public int delay;

        public LagPacket(Packet<?> packet) {
            this.packet = packet;
            this.delay = 0;
        }
    }
}
