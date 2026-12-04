package myau.module.modules;

import myau.Myau;
import myau.event.EventTarget;
import myau.events.KnockbackEvent;
import myau.events.LivingUpdateEvent;
import myau.mixin.IAccessorEntity;
import myau.module.Category;
import myau.module.Module;
import myau.property.properties.BooleanProperty;
import myau.property.properties.PercentProperty;
import myau.util.ChatUtil;
import myau.util.PlayerUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.potion.Potion;
import java.util.Random;

public class JumpReset extends Module {
    private static final Minecraft mc = Minecraft.getMinecraft();
    
    public final PercentProperty chance = new PercentProperty("chance", 100);
    public final BooleanProperty dbg = new BooleanProperty("debug", false);
    public final BooleanProperty predict = new BooleanProperty("predict", false);
    public final BooleanProperty botCheck = new BooleanProperty("bot-check", true, this.predict::getValue);
    public final BooleanProperty teamCheck = new BooleanProperty("team-check", true, this.predict::getValue);

    private boolean jumpFlag = false;
    private final Random randomChance = new Random();
    private long kbReceiveTime = 0L;   // 0 = 無有效計時

    public JumpReset() {
        super("JumpReset", "Jump reset on knockback", Category.COMBAT, 0, false, false);
    }

    private boolean isInLiquidOrWeb() {
        return mc.thePlayer.isInWater() || mc.thePlayer.isInLava() || ((IAccessorEntity) mc.thePlayer).getIsInWeb();
    }

    private boolean canJump() {
        return mc.thePlayer.onGround
                && mc.thePlayer.isSprinting()
                && !mc.thePlayer.isPotionActive(Potion.jump)
                && !this.isInLiquidOrWeb();
    }

    private void tryJump(boolean fromPredict) {
        if (!this.canJump()) {
            return;
        }
        boolean applyThisTime = this.randomChance.nextDouble() <= (double) this.chance.getValue() / 100.0;
        if (!applyThisTime) {
            return;
        }

        mc.thePlayer.movementInput.jump = true;

        if (this.dbg.getValue()) {
            String timeStr;
            if (this.kbReceiveTime == 0L) {
                timeStr = "- ms";
            } else {
                long elapsedNs = System.nanoTime() - this.kbReceiveTime;
                double elapsedMs = elapsedNs / 1_000_000.0;
                timeStr = String.format("%.2f", elapsedMs) + "ms";
            }
            String tag = fromPredict ? "Jump §e(Predict) §7(" : "Jump §7(";
            ChatUtil.sendFormatted(Myau.clientName + tag + timeStr + ")");
        }

        // 每次成功 jump 後重設
        this.kbReceiveTime = 0L;
    }

    @EventTarget
    public void onKnockback(KnockbackEvent event) {
        if (this.isEnabled() && !event.isCancelled()) {
            this.jumpFlag = event.getY() > 0.0;
            if (this.jumpFlag) {
                this.kbReceiveTime = System.nanoTime();
            }
        }
    }

    @EventTarget
    public void onLivingUpdate(LivingUpdateEvent event) {
        // 1) 一般 KB 路徑
        if (this.jumpFlag) {
            this.jumpFlag = false;
            this.tryJump(false);
            return;
        }

        // 2) Predict 路徑：使用 PlayerUtil.damagePredict
        if (this.predict.getValue() && PlayerUtil.damagePredict(this.botCheck.getValue(), this.teamCheck.getValue())) {
            if (this.dbg.getValue()) {
                ChatUtil.sendFormatted(Myau.clientName + "DamagePredict §7(PlayerUtil)");
            }
            this.tryJump(true);
        }
    }

    @Override
    public String[] getSuffix() {
        int chanceValue = this.chance.getValue();
        if (this.predict.getValue()) {
            return new String[]{chanceValue + "%", "P"};
        }
        return new String[]{chanceValue + "%"};
    }
}
