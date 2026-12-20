package myau.module.modules;

import myau.Myau;
import myau.event.EventTarget;
import myau.events.Render3DEvent;
import myau.mixin.IAccessorRenderManager;
import myau.module.Category;
import myau.module.Module;
import myau.property.properties.BooleanProperty;
import myau.property.properties.ColorProperty;
import myau.property.properties.ModeProperty;
import myau.util.RenderUtil;
import net.minecraft.block.Block;
import net.minecraft.block.BlockSkull;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntitySkull;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;

import java.awt.*;
import java.util.stream.Collectors;

public class SkullESP extends Module {
    private static final Minecraft mc = Minecraft.getMinecraft();
    public final ModeProperty mode = new ModeProperty("mode", 0, new String[]{"DEFAULT", "FULL"});
    public final ModeProperty color = new ModeProperty("color", 0, new String[]{"CUSTOM", "HUD"});
    public final ColorProperty customColor;
    public final BooleanProperty outline;

    public SkullESP() {
        super("SkullESP", "Highlights skull blocks through walls.", Category.RENDER, 0, false, true);
        this.customColor = new ColorProperty("custom-color", new Color(255, 85, 255).getRGB(), () -> this.color.getValue() == 0);
        this.outline = new BooleanProperty("outline", false);
    }

    private Color getColor() {
        switch (this.color.getValue()) {
            case 0:
                return new Color(this.customColor.getValue());
            case 1:
                return ((HUD) Myau.moduleManager.modules.get(HUD.class)).getColor(System.currentTimeMillis());
            default:
                return new Color(-1);
        }
    }

    private AxisAlignedBB getSkullBox(BlockPos pos) {
        // FULL：整個 1x1x1 方塊
        if (this.mode.getValue() == 1) {
            return new AxisAlignedBB(
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    (double) pos.getX() + 1.0,
                    (double) pos.getY() + 1.0,
                    (double) pos.getZ() + 1.0
            );
        }

        // DEFAULT：盡量貼齊頭顱實際邊框
        Block block = mc.theWorld.getBlockState(pos).getBlock();
        if (block instanceof BlockSkull) {
            AxisAlignedBB selected = block.getSelectedBoundingBox(mc.theWorld, pos);
            if (selected != null) {
                return selected;
            }
        }

        // fallback：地上頭顱常見碰撞箱（約 0.5 高、置中）
        return new AxisAlignedBB(
                (double) pos.getX() + 0.25,
                pos.getY(),
                (double) pos.getZ() + 0.25,
                (double) pos.getX() + 0.75,
                (double) pos.getY() + 0.5,
                (double) pos.getZ() + 0.75
        );
    }

    @EventTarget
    public void onRender(Render3DEvent event) {
        if (!this.isEnabled() || mc.theWorld == null) {
            return;
        }

        RenderUtil.enableRenderState();
        Color drawColor = this.getColor();
        int r = drawColor.getRed();
        int g = drawColor.getGreen();
        int b = drawColor.getBlue();

        for (TileEntity tile : mc.theWorld.loadedTileEntityList.stream()
                .filter(te -> te instanceof TileEntitySkull)
                .collect(Collectors.toList())) {

            BlockPos pos = tile.getPos();
            Block block = mc.theWorld.getBlockState(pos).getBlock();
            if (!(block instanceof BlockSkull)) {
                continue;
            }

            AxisAlignedBB aabb = this.getSkullBox(pos).offset(
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosX(),
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosY(),
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosZ()
            );

            // 與 BedESP 相同：先外框（可選），再填滿
            if (this.outline.getValue()) {
                RenderUtil.drawBoundingBox(aabb, r, g, b, 255, 1.5F);
            }
            RenderUtil.drawFilledBox(aabb, r, g, b);
        }
        RenderUtil.disableRenderState();
    }
}
