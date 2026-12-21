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

    /**
     * 依 1.8.9 BlockSkull.setBlockBoundsBasedOnState 的數值，
     * 為「單一」頭顱獨立計算 AABB，避免共用 Block bounds 被其他頭顱覆蓋。
     */
    private AxisAlignedBB getSkullBox(BlockPos pos, IBlockState state) {
        // FULL：整格
        if (this.mode.getValue() == 1) {
            return new AxisAlignedBB(
                    pos.getX(), pos.getY(), pos.getZ(),
                    pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0
            );
        }

        EnumFacing facing = EnumFacing.UP;
        try {
            facing = state.getValue(BlockSkull.FACING);
        } catch (Exception ignored) {
            // fallback UP
        }

        double minX, minY, minZ, maxX, maxY, maxZ;

        // 與原版 BlockSkull.setBlockBoundsBasedOnState 一致
        switch (facing) {
            case NORTH:
                // 貼北牆：z 偏大
                minX = 0.25; minY = 0.25; minZ = 0.5;
                maxX = 0.75; maxY = 0.75; maxZ = 1.0;
                break;
            case SOUTH:
                // 貼南牆：z 偏小
                minX = 0.25; minY = 0.25; minZ = 0.0;
                maxX = 0.75; maxY = 0.75; maxZ = 0.5;
                break;
            case WEST:
                // 貼西牆：x 偏大
                minX = 0.5; minY = 0.25; minZ = 0.25;
                maxX = 1.0; maxY = 0.75; maxZ = 0.75;
                break;
            case EAST:
                // 貼東牆：x 偏小
                minX = 0.0; minY = 0.25; minZ = 0.25;
                maxX = 0.5; maxY = 0.75; maxZ = 0.75;
                break;
            case UP:
            case DOWN:
            default:
                // 放在地上（預設）
                minX = 0.25; minY = 0.0; minZ = 0.25;
                maxX = 0.75; maxY = 0.5; maxZ = 0.75;
                break;
        }

        return new AxisAlignedBB(
                pos.getX() + minX,
                pos.getY() + minY,
                pos.getZ() + minZ,
                pos.getX() + maxX,
                pos.getY() + maxY,
                pos.getZ() + maxZ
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
            IBlockState state = mc.theWorld.getBlockState(pos);
            Block block = state.getBlock();
            if (!(block instanceof BlockSkull)) {
                continue;
            }

            AxisAlignedBB aabb = this.getSkullBox(pos, state).offset(
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosX(),
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosY(),
                    -((IAccessorRenderManager) mc.getRenderManager()).getRenderPosZ()
            );

            if (this.outline.getValue()) {
                RenderUtil.drawBoundingBox(aabb, r, g, b, 255, 1.5F);
            }
            RenderUtil.drawFilledBox(aabb, r, g, b);
        }
        RenderUtil.disableRenderState();
    }
}
