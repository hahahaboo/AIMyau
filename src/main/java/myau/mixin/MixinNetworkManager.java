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
import net.minecraft.network.play.client.C00PacketKeepAlive;
import net.minecraft.network.play.client.C01PacketChatMessage;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.Future;

/**
 * 入站：
 *   DelayManager.shouldDelay → hold 進 pipeline 並 cancel
 *   否則與原版相同：只 fire PacketEvent，僅在 event cancel 時才 cancel
 *   （不可自行 processPacket，否則登入 / 進世界會壞）
 *
 * 出站：
 *   PacketEvent(SEND) → playerState → outboundPipeline（blink→lag）
 *   僅在 pipeline hold 時 cancel；PASS 交給 vanilla send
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
            // Delay hold：封包進 inbound pipeline，不交給 vanilla
            if (Myau.delayManager != null
                    && Myau.delayManager.shouldDelay((Packet<INetHandlerPlayClient>) packet)) {
                callbackInfo.cancel();
                return;
            }
            // 與原版一致：只發 RECEIVE event，不自行 process
            // BackTrack 等模組仍走 PacketEvent；未 cancel 則讓 channelRead0 繼續
            PacketEvent event = new PacketEvent(EventType.RECEIVE, packet);
            EventManager.call(event);
            if (event.isCancelled()) {
                callbackInfo.cancel();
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

            if (Myau.playerStateManager == null) {
                return;
            }

            if (Myau.outboundPipeline != null) {
                if (!Myau.outboundPipeline.isFlushing()) {
                    Myau.playerStateManager.handlePacket(packet);
                }
                // KeepAlive / Chat 不進 pipeline（與原 Blink/Lag 例外一致）
                if (isOutboundExempt(packet)) {
                    return;
                }
                // true = 被 hold → cancel；false = 交給 vanilla send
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
            if (Myau.playerStateManager == null) {
                return;
            }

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

    private static boolean isOutboundExempt(Packet<?> packet) {
        return packet instanceof C00PacketKeepAlive || packet instanceof C01PacketChatMessage;
    }
}
