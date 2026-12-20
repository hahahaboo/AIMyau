package myau.module.modules;

import myau.event.EventTarget;
import myau.events.Render3DEvent;
import myau.mixin.IAccessorRenderManager;
import myau.module.Category;
import myau.module.Module;
import myau.property.properties.ColorProperty;
import myau.property.properties.ModeProperty;
import myau.util.RenderUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntitySkull;
import net.minecraft.util.AxisAlignedBB;

import java.awt.*;
import java.util.stream.Collectors;

public class SkullESP extends Module {
    private static final Minecraft mc = Minecraft.getMinecraft();
    public final ModeProperty mode = new ModeProperty("mode", 1, new String[]{"2D", "3D", "OUTLINE"});
    public final ColorProperty color;

    public SkullESP() {
        super("SkullESP", "Highlights skull blocks through walls.", Category.RENDER, 0, false, true);
        this.color = new ColorProperty("color", new Color(255, 85, 255).getRGB());
    }

    @EventTarget
    public void onRender(Render3DEvent event) {
        if (!this.isEnabled() || mc.theWorld == null) {
            return;
        }

        RenderUtil.enableRenderState();
        Color c = new Color(this.color.getValue());
        int r = c.getRed();
        int g = c.getGreen();
        int b = c.getBlue();

        for (TileEntity tile : mc.theWorld.loadedTileEntityList.stream()
                .filter(te -> te instanceof TileEntitySkull)
                .collect(Collectors.toList())) {

            TileEntitySkull skull = (TileEntitySkull) tile;

            AxisAlignedBB aabb = new AxisAlignedBB(
                    skull.getPos().getX(),
                    skull.getPos().getY(),
                    skull.getPos().getZ(),
                    (double) skull.getPos().getX() + 1.0,
                    (double) skull.getPos().getY() + 1.0,
                    (double) skull.getPos().getZ() + 1.0
            ).offset(
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosX(),
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosY(),
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosZ()
            );

            switch (this.mode.getValue()) {
                case 0: // 2D - 外框
                    RenderUtil.drawBoundingBox(aabb, r, g, b, 255, 1.5F);
                    break;
                case 1: // 3D - 填滿
                    RenderUtil.drawFilledBox(aabb, r, g, b);
                    break;
                case 2: // OUTLINE - 外框
                    RenderUtil.drawBoundingBox(aabb, r, g, b, 255, 1.5F);
                    break;
                default:
                    break;
            }
        }
        RenderUtil.disableRenderState();
    }
}
