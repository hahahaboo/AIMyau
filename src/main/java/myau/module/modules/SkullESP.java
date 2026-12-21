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
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntitySkull;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;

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

    private EnumFacing getSkullFacing(IBlockState state) {
        try {
            return state.getValue(BlockSkull.FACING);
        } catch (Exception e) {
            return EnumFacing.UP;
        }
    }

    /**
     * 視覺中心 + 朝向（對齊 TileEntitySkullRenderer）
     * floor: 中心 (0.5, 0.25, 0.5)，yaw = skullRotation * 22.5
     * wall: 貼牆中心 + 固定朝外 yaw
     */
    private void drawVisualSkull(BlockPos pos, EnumFacing facing, int skullRotation, int r, int g, int b) {
        double rx = ((IAccessorRenderManager) mc.getRenderManager()).getRenderPosX();
        double ry = ((IAccessorRenderManager) mc.getRenderManager()).getRenderPosY();
        double rz = ((IAccessorRenderManager) mc.getRenderManager()).getRenderPosZ();

        double x = pos.getX() - rx;
        double y = pos.getY() - ry;
        double z = pos.getZ() - rz;

        double cx;
        double cy;
        double cz;
        float yaw;

        switch (facing) {
            case NORTH:
                cx = x + 0.5;
                cy = y + 0.5;
                cz = z + 0.75;
                yaw = 0.0F;
                break;
            case SOUTH:
                cx = x + 0.5;
                cy = y + 0.5;
                cz = z + 0.25;
                yaw = 180.0F;
                break;
            case WEST:
                cx = x + 0.75;
                cy = y + 0.5;
                cz = z + 0.5;
                yaw = 90.0F;
                break;
            case EAST:
                cx = x + 0.25;
                cy = y + 0.5;
                cz = z + 0.5;
                yaw = 270.0F;
                break;
            case UP:
            case DOWN:
            default:
                cx = x + 0.5;
                cy = y + 0.25;
                cz = z + 0.5;
                // 與原版模型相同：每格 22.5°
                yaw = skullRotation * 22.5F;
                break;
        }

        // 頭顱視覺大小約 0.5³，以中心為原點的 local box
        AxisAlignedBB local = new AxisAlignedBB(-0.25, -0.25, -0.25, 0.25, 0.25, 0.25);

        GlStateManager.pushMatrix();
        GlStateManager.translate(cx, cy, cz);
        GlStateManager.rotate(-yaw, 0.0F, 1.0F, 0.0F);

        if (this.outline.getValue()) {
            RenderUtil.drawBoundingBox(local, r, g, b, 255, 1.5F);
        }
        RenderUtil.drawFilledBox(local, r, g, b);

        GlStateManager.popMatrix();
    }

    private void drawFullBlock(BlockPos pos, int r, int g, int b) {
        AxisAlignedBB aabb = new AxisAlignedBB(
                pos.getX(), pos.getY(), pos.getZ(),
                pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0
        ).offset(
                -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosX(),
                -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosY(),
                -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosZ()
        );

        if (this.outline.getValue()) {
            RenderUtil.drawBoundingBox(aabb, r, g, b, 255, 1.5F);
        }
        RenderUtil.drawFilledBox(aabb, r, g, b);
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

            TileEntitySkull skull = (TileEntitySkull) tile;
            BlockPos pos = skull.getPos();
            IBlockState state = mc.theWorld.getBlockState(pos);
            if (!(state.getBlock() instanceof BlockSkull)) {
                continue;
            }

            if (this.mode.getValue() == 1) {
                // FULL：整格，不旋轉
                this.drawFullBlock(pos, r, g, b);
            } else {
                // DEFAULT：視覺對齊（放置面 + 旋轉）
                EnumFacing facing = this.getSkullFacing(state);
                int rotation = skull.getSkullRotation(); // 0–15
                this.drawVisualSkull(pos, facing, rotation, r, g, b);
            }
        }
        RenderUtil.disableRenderState();
    }
}
