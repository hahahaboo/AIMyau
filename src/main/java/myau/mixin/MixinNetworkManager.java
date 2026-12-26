package myau.mixin;

import io.netty.channel.ChannelHandlerContext;
import io.netty.util.concurrent.GenericFutureListener;
import myau.Myau;
import myau.event.EventManager;
import myau.event.types.EventType;
import myau.events.PacketEvent;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.play.INetHandlerPlayClient;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.Future;

/**
 * 入站：DelayManager.shouldDelay（例外邏輯保留）→ hold 進 inbound pipeline
 *       否則 inboundPipeline.dispatchReceive（PacketEvent + process，BackTrack 不改）
 * 出站：PacketEvent(SEND) → playerStateManager → outboundPipeline.handleOutbound
 *       （blink → lag 統一 FIFO；未 hold 則 false，交給 vanilla send）
 */
@SideOnly(Side.CLIENT)
@Mixin({NetworkManager.class})
public abstract class MixinNetworkManager {
    @Inject(
            method = {"channelRead0*"},
            at = {@At("HEAD")},
            cancellable = true
    )
    @SuppressWarnings("unchecked")
    private void channelRead0(ChannelHandlerContext channelHandlerContext, Packet<?> packet, CallbackInfo callbackInfo) {
        if (!packet.getClass().getName().startsWith("net.minecraft.network.play.client")) {
            // 1) Delay 例外與是否 hold：仍由 DelayManager.shouldDelay 決定（功能不變）
            if (Myau.delayManager != null && Myau.delayManager.shouldDelay((Packet<INetHandlerPlayClient>) packet)) {
                // shouldDelay 內部已 hold 進 inbound pipeline
                callbackInfo.cancel();
            } else if (Myau.inboundPipeline != null) {
                // 2) 未 delay：統一 fire RECEIVE event + process（BackTrack 走 Event）
                Myau.inboundPipeline.dispatchReceive(packet);
                callbackInfo.cancel();
            } else {
                // 後備：原邏輯
                PacketEvent event = new PacketEvent(EventType.RECEIVE, packet);
                EventManager.call(event);
                if (event.isCancelled()) {
                    callbackInfo.cancel();
                }
            }
        }
    }

    @Inject(
            method = {"sendPacket(Lnet/minecraft/network/Packet;)V"},
            at = {@At("HEAD")},
            cancellable = true
    )
    private void sendPacket(Packet<?> packet, CallbackInfo callbackInfo) {
        if (!packet.getClass().getName().startsWith("net.minecraft.network.play.server")) {
            PacketEvent event = new PacketEvent(EventType.SEND, packet);
            EventManager.call(event);
            if (event.isCancelled()) {
                callbackInfo.cancel();
                return;
            }

            if (Myau.playerStateManager != null) {
                if (Myau.outboundPipeline != null) {
                    if (!Myau.outboundPipeline.isFlushing()) {
                        Myau.playerStateManager.handlePacket(packet);
                    }
                    // 例外封包（KeepAlive / Chat）不進 pipeline hold，與原 Lag/Blink 一致
                    if (isOutboundExempt(packet)) {
                        return;
                    }
                    if (Myau.outboundPipeline.handleOutbound(packet)) {
                        callbackInfo.cancel();
                    }
                    // false → 不 cancel，交給 vanilla send
                } else if (Myau.blinkManager != null && Myau.lagManager != null) {
                    // 後備：原路徑
                    if (!Myau.lagManager.isFlushing()) {
                        Myau.playerStateManager.handlePacket(packet);
                        if (Myau.blinkManager.isBlinking()) {
                            if (Myau.blinkManager.offerPacket(packet)) {
                                callbackInfo.cancel();
                                return;
                            }
                        }
                        if (Myau.lagManager.handlePacket(packet)) {
                            callbackInfo.cancel();
                        }
                    }
                }
            }
        }
    }

    @Inject(
            method = {"sendPacket(Lnet/minecraft/network/Packet;Lio/netty/util/concurrent/GenericFutureListener;[Lio/netty/util/concurrent/GenericFutureListener;)V"},
            at = {@At("HEAD")},
            cancellable = true
    )
    private void sendPacket2(
            Packet<?> packet,
            GenericFutureListener<? extends Future<? super Void>> genericFutureListener,
            GenericFutureListener<? extends Future<? super Void>>[] arr,
            CallbackInfo callbackInfo
    ) {
        if (!packet.getClass().getName().startsWith("net.minecraft.network.play.server")) {
            if (Myau.playerStateManager != null) {
                if (Myau.outboundPipeline != null) {
                    if (!Myau.outboundPipeline.isFlushing()) {
                        Myau.playerStateManager.handlePacket(packet);
                    }
                    if (isOutboundExempt(packet)) {
                        return;
                    }
                    if (Myau.outboundPipeline.handleOutbound(packet)) {
                        callbackInfo.cancel();
                    }
                } else if (Myau.blinkManager != null && Myau.lagManager != null) {
                    if (!Myau.lagManager.isFlushing()) {
                        Myau.playerStateManager.handlePacket(packet);
                        if (Myau.blinkManager.isBlinking()) {
                            if (Myau.blinkManager.offerPacket(packet)) {
                                callbackInfo.cancel();
                                return;
                            }
                        }
                        if (Myau.lagManager.handlePacket(packet)) {
                            callbackInfo.cancel();
                        }
                    }
                }
            }
        }
    }

    private static boolean isOutboundExempt(Packet<?> packet) {
        return packet instanceof net.minecraft.network.play.client.C00PacketKeepAlive
                || packet instanceof net.minecraft.network.play.client.C01PacketChatMessage;
    }
}
