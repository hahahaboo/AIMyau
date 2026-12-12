package myau.module.modules;

import myau.event.EventTarget;
import myau.event.types.EventType;
import myau.events.LoadWorldEvent;
import myau.events.PacketEvent;
import myau.events.TickEvent;
import myau.module.Category;
import myau.module.Module;
import myau.util.KeyBindUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.server.S02PacketChat;

public class AutoBack extends Module {

    private static final Minecraft mc = Minecraft.getMinecraft();
    private boolean walking;
    private int iron, gold;

    public AutoBack() {
        super("AutoBack", "auto backward when bedwars start", Category.MISC, 0, false, false);
    }

    @Override
    public void onDisabled() {
        walking = false;
        KeyBindUtil.setKeyBindState(mc.gameSettings.keyBindBack.getKeyCode(), false);
    }

    private int count(Item item) {
        int c = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.thePlayer.inventory.getStackInSlot(i);
            if (s != null && s.getItem() == item) c += s.stackSize;
        }
        return c;
    }

    @EventTarget
    public void onPacket(PacketEvent e) {
        if (!isEnabled() || e.getType() != EventType.RECEIVE) return;
        if (e.getPacket() instanceof net.minecraft.network.play.server.S02PacketChat) {
            S02PacketChat chatPacket = (S02PacketChat) e.getPacket();
            String stripped = chatPacket.getChatComponent().getUnformattedText().trim();
            boolean check = stripped.contains("Protect your bed and destroy the enemy beds.");
            if (check) {
                iron = count(Items.iron_ingot);
                gold = count(Items.gold_ingot);
                walking = true;
                check = false;
            }
        }
    }

    @EventTarget
    public void onTick(TickEvent e) {
        if (!isEnabled() || e.getType() != EventType.PRE || mc.thePlayer == null) return;

        if (walking) {
            if (KeyBindUtil.isKeyDown(mc.gameSettings.keyBindForward.getKeyCode())
                    || KeyBindUtil.isKeyDown(mc.gameSettings.keyBindLeft.getKeyCode())
                    || KeyBindUtil.isKeyDown(mc.gameSettings.keyBindRight.getKeyCode())
                    || count(Items.iron_ingot) > iron
                    || count(Items.gold_ingot) > gold) {
                walking = false;
                KeyBindUtil.setKeyBindState(mc.gameSettings.keyBindBack.getKeyCode(), false);
            }
        }
        if (walking) {
          KeyBindUtil.setKeyBindState(mc.gameSettings.keyBindBack.getKeyCode(), true);
        }
    }

    @EventTarget
    public void onWorld(LoadWorldEvent e) {
        walking = false;
        KeyBindUtil.setKeyBindState(mc.gameSettings.keyBindBack.getKeyCode(), false);
    }
}
