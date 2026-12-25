package com.facepayisland.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 独立自绘 Face ID 动效 20 套差异化原创版式枚举（纯 Java，零 Android 依赖）。
 *
 * 两大系列：
 * - 经典方卡系列（11 套，统一 120×96dp / 默认圆角 26dp，精准适配三档尺寸与自定义圆角）：
 *   1. 星海棱镜  2. 虹膜光圈  3. 日珥日冕  4. 量子晶格  5. 双螺旋链
 *   6. 流体液滴  7. 折纸风车  8. 脉冲心电  9. 星门隧道  10. 赛博取景  11. 引力星系
 * - 多元异形系列（9 套，独立比例与轮廓）：
 *   12. 灵动胶囊  13. 生物横幅  14. 极光圆章  15. 拓扑网格  16. 瑞士极简
 *   17. 声波脉动  18. 星轨雷达  19. 液态星云  20. 机甲切角
 */
public enum OverlayTheme {

    // ════════════════════ 经典方卡系列（11 套，统一 120×96dp） ════════════════════

    /** 1. 星海棱镜（默认）：双层反向流光弧 + 8 颗双轨星尘 + 液态圆角取景框。 */
    OCEAN_PRISM(
            "ocean_prism",
            "星海棱镜",
            "经典方卡",
            "双层反向流光弧 · 双轨星尘 · 涟漪对勾",
            ThemeCategory.CLASSIC_SQUARE, false,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFF38BDF8, 0xFF6366F1, 0xFF38BDF8, 0xFF30D158, 0xFFF18F9E
    ),

    /** 2. 虹膜光圈（新增）：6 片机械光圈叶片呼吸开合 + 18 道虹膜放射纹 + 中心焦核。 */
    IRIS_APERTURE(
            "iris_aperture",
            "虹膜光圈",
            "经典方卡",
            "6 叶光学快门开合 · 虹膜放射纹 · 聚光焦核",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFF06B6D4, 0xFF3B82F6, 0xFF22D3EE, 0xFF30D158, 0xFFFB7185
    ),

    /** 3. 日珥日冕（新增）：黑曜石日食内核 + 16 道跃动日珥尖芒 + 炽金辉环。 */
    SOLAR_CORONA(
            "solar_corona",
            "日珥日冕",
            "经典方卡",
            "黑曜日食核 · 16 道跃动日珥 · 暖金流火辉环",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFFFB923C, 0xFFFACC15, 0xFFF97316, 0xFF34D399, 0xFFEF4444
    ),

    /** 4. 量子晶格（新增）：真 3D 透视旋转双层嵌套立方体 + 顶点能量脉冲。 */
    QUANTUM_CUBE(
            "quantum_cube",
            "量子晶格",
            "经典方卡",
            "3D 透视自旋双层立方体 · 节点星光脉冲",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFF8B5CF6, 0xFF22D3EE, 0xFFA78BFA, 0xFF30D158, 0xFFF43F5E
    ),

    /** 5. 双螺旋链（新增）：3D 立体基因双螺旋横贯 + 7 对碱基连接桥动态翻转。 */
    DNA_HELIX(
            "dna_helix",
            "双螺旋链",
            "经典方卡",
            "立体基因双螺旋 · 7 对碱基动态深度翻转",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFF10B981, 0xFF06B6D4, 0xFF34D399, 0xFF22C55E, 0xFFFB7185
    ),

    /** 6. 流体液滴（新增）：4 颗高饱和活力有机熔球吞吐公转 + 中心高光珠。 */
    MORPH_BLOBS(
            "morph_blobs",
            "流体液滴",
            "经典方卡",
            "4 颗有机熔球环绕聚合 · 柔光波纹 · 饱满珠核",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFFFB7185, 0xFFF59E0B, 0xFFF472B6, 0xFF34D399, 0xFFEF4444
    ),

    /** 7. 折纸风车（新增）：6 片半透明几何菱形花瓣万花筒式旋转绽放 + 菱钻星芯。 */
    ORIGAMI_BLOOM(
            "origami_bloom",
            "折纸风车",
            "经典方卡",
            "6 片几何花瓣万花筒绽放 · 亮边轮廓 · 菱钻星芯",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFFF472B6, 0xFFA78BFA, 0xFFE879F9, 0xFF34D399, 0xFFF43F5E
    ),

    /** 8. 脉冲心电（新增）：示波器微格底纹 + 活体 QRS 波形光迹与移动荧光点。 */
    HEARTBEAT_ECG(
            "heartbeat_ecg",
            "脉冲心电",
            "经典方卡",
            "微格生物示波器 · QRS 活体脉冲光迹 · 呼吸指示灯",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFFF43F5E, 0xFF38BDF8, 0xFFFB7185, 0xFF22C55E, 0xFFEF4444
    ),

    /** 9. 星门隧道（新增）：5 层嵌套圆角矩形星门持续向镜头透视涌动。 */
    WARP_PORTAL(
            "warp_portal",
            "星门隧道",
            "经典方卡",
            "5 层透视圆角星门跃迁 · 交替错角 · 深空沉浸感",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFF6366F1, 0xFF38BDF8, 0xFF818CF8, 0xFF30D158, 0xFFF43F5E
    ),

    /** 10. 赛博取景（新增）：动态呼吸 L 形战术合焦框 + 旋转虚线测距环 + 四向微标尺。 */
    CYBER_RETICLE(
            "cyber_reticle",
            "赛博取景",
            "经典方卡",
            "自动合焦 L 形视场 · 旋转虚线测距环 · 微标尺",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFFFACC15, 0xFF2DD4BF, 0xFFFDE047, 0xFF22C55E, 0xFFEF4444
    ),

    /** 11. 引力星系（新增）：±32° 双倾角立体椭圆轨道 + 三颗绕轨行星与光尾。 */
    GRAVITY_GALAXY(
            "gravity_galaxy",
            "引力星系",
            "经典方卡",
            "双倾角立体椭圆星轨 · 三星飞驰尾迹 · 脉动恒星核",
            ThemeCategory.CLASSIC_SQUARE, true,
            120f, 96f, 26, ShapeKind.ROUNDED_RECT,
            0xFF22D3EE, 0xFFF472B6, 0xFF38BDF8, 0xFF34D399, 0xFFFB7185
    ),

    // ════════════════════ 多元异形系列（9 套，独立外轮廓） ════════════════════

    /** 12. 灵动胶囊：横长药丸双栏 · 左微光面容 + 中状态文案 + 右旋转弧线。 */
    PILL_CAPSULE(
            "pill_capsule",
            "灵动胶囊",
            "横长药丸",
            "左图标 + 中状态文 + 右旋转弧线，轻巧贴合顶栏",
            ThemeCategory.DIVERSE_SHAPE, false,
            196f, 46f, 23, ShapeKind.FULL_PILL,
            0xFF38BDF8, 0xFF818CF8, 0xFF38BDF8, 0xFF30D158, 0xFFF43F5E
    ),

    /** 13. 生物横幅：宽幅金融验证横条 · 左扫描圆槽 + 右双行主副文 + 底部贯穿流光条。 */
    SPLIT_BANNER(
            "split_banner",
            "生物横幅",
            "宽幅横条",
            "左圆环槽 + 右双行标题说明 + 底部扫频进度光条",
            ThemeCategory.DIVERSE_SHAPE, false,
            224f, 62f, 20, ShapeKind.ROUNDED_RECT,
            0xFF0EA5E9, 0xFF22D3EE, 0xFF38BDF8, 0xFF22C55E, 0xFFFB7185
    ),

    /** 14. 极光圆章：纯正圆悬浮微章 · 无矩形背景，三层同心极光弧 + 扫频光幕。 */
    ORB_BADGE(
            "orb_badge",
            "极光圆章",
            "正圆徽章",
            "纯正圆轻盈浮章 · 三层极光能量环 · 柔和扫频光幕",
            ThemeCategory.DIVERSE_SHAPE, false,
            78f, 78f, 39, ShapeKind.CIRCLE,
            0xFF34D399, 0xFFA78BFA, 0xFF22D3EE, 0xFF34D399, 0xFFFB7185
    ),

    /** 15. 拓扑网格：16:9 宽屏生物扫描窗 · 立体多边形面部拓扑点阵 + 激光扫描面。 */
    MESH_SCAN(
            "mesh_scan",
            "拓扑网格",
            "点阵宽窗",
            "16:9 宽窗 · 立体面部几何拓扑点阵 + 扫频激光面",
            ThemeCategory.DIVERSE_SHAPE, false,
            168f, 86f, 22, ShapeKind.ROUNDED_RECT,
            0xFF22D3EE, 0xFF6366F1, 0xFF38BDF8, 0xFF30D158, 0xFFF43F5E
    ),

    /** 16. 瑞士极简：修长竖版极简卡 · 上高对比视差追踪框 + 下精炼状态标签。 */
    MINIMAL_CARD(
            "minimal_card",
            "瑞士极简",
            "竖版极简",
            "修长竖卡 · 活体视差追踪 + 下方标签 · 四角闭圆对勾",
            ThemeCategory.DIVERSE_SHAPE, false,
            92f, 114f, 24, ShapeKind.ROUNDED_RECT,
            0xFFFFFFFF, 0xFF94A3B8, 0xFFE2E8F0, 0xFF30D158, 0xFFFF453A
    ),

    /** 17. 声波脉动：极致纤薄律动胶囊 · 9 根多频对称声波光柱，低遮挡高灵动感。 */
    WAVE_BARS(
            "wave_bars",
            "声波脉动",
            "纤薄律动",
            "极致纤薄药丸 · 9 柱多频光柱律动 · 瞬时收束对勾",
            ThemeCategory.DIVERSE_SHAPE, false,
            168f, 40f, 20, ShapeKind.FULL_PILL,
            0xFF60A5FA, 0xFFC084FC, 0xFF38BDF8, 0xFF34D399, 0xFFFB7185
    ),

    /** 18. 星轨雷达：正圆精密仪表盘 · 32 刻度分度环 + 旋转雷达扫频扇面 + 十字准星。 */
    ORBIT_RADAR(
            "orbit_radar",
            "星轨雷达",
            "正圆仪表",
            "32 刻度精密圆盘 · 旋转雷达扇区余辉 + 十字准星",
            ThemeCategory.DIVERSE_SHAPE, false,
            98f, 98f, 49, ShapeKind.CIRCLE,
            0xFF06B6D4, 0xFFF59E0B, 0xFF22D3EE, 0xFF22C55E, 0xFFF97316
    ),

    /** 19. 液态星云：宽圆角琉璃卡 · 三球游走柔光星云底纹 + 居中同心水波星芒。 */
    LIQUID_AURORA(
            "liquid_aurora",
            "液态星云",
            "琉璃横卡",
            "三光球流动星云底 · 玻璃高光边 · 同心水波星芒",
            ThemeCategory.DIVERSE_SHAPE, false,
            152f, 84f, 28, ShapeKind.ROUNDED_RECT,
            0xFFC084FC, 0xFFF472B6, 0xFF38BDF8, 0xFF34D399, 0xFFFB7185
    ),

    /** 20. 机甲切角：45° 八边形斜切战术 HUD · 左旋转六边形核心 + 右 5 格充能能量条。 */
    MECH_HUD(
            "mech_hud",
            "机甲切角",
            "八角HUD",
            "45° 斜切八边形战术框 · 六边形核心 + 5 格充能条",
            ThemeCategory.DIVERSE_SHAPE, false,
            178f, 66f, 12, ShapeKind.CHAMFERED_HUD,
            0xFFF59E0B, 0xFF38BDF8, 0xFFFBBF24, 0xFF22C55E, 0xFFEF4444
    );

    public enum ThemeCategory {
        CLASSIC_SQUARE("经典方卡"),
        DIVERSE_SHAPE("多元异形");

        public final String displayName;

        ThemeCategory(String displayName) {
            this.displayName = displayName;
        }
    }

    public enum ShapeKind {
        ROUNDED_RECT,
        FULL_PILL,
        CIRCLE,
        CHAMFERED_HUD
    }

    public final String wireValue;
    public final String displayName;
    public final String layoutBadge;
    public final String description;
    public final ThemeCategory category;
    public final boolean isNewInV14;
    public final float baseWidthDp;
    public final float baseHeightDp;
    public final int defaultCornerDp;
    public final ShapeKind shapeKind;
    public final int defaultPrimaryColor;
    public final int defaultSecondaryColor;
    public final int defaultGlowColor;
    public final int successColor;
    public final int failColor;

    OverlayTheme(String wireValue,
                 String displayName,
                 String layoutBadge,
                 String description,
                 ThemeCategory category,
                 boolean isNewInV14,
                 float baseWidthDp,
                 float baseHeightDp,
                 int defaultCornerDp,
                 ShapeKind shapeKind,
                 int defaultPrimaryColor,
                 int defaultSecondaryColor,
                 int defaultGlowColor,
                 int successColor,
                 int failColor) {
        this.wireValue = wireValue;
        this.displayName = displayName;
        this.layoutBadge = layoutBadge;
        this.description = description;
        this.category = category;
        this.isNewInV14 = isNewInV14;
        this.baseWidthDp = baseWidthDp;
        this.baseHeightDp = baseHeightDp;
        this.defaultCornerDp = defaultCornerDp;
        this.shapeKind = shapeKind;
        this.defaultPrimaryColor = defaultPrimaryColor;
        this.defaultSecondaryColor = defaultSecondaryColor;
        this.defaultGlowColor = defaultGlowColor;
        this.successColor = successColor;
        this.failColor = failColor;
    }

    public boolean isClassicSquare() {
        return category == ThemeCategory.CLASSIC_SQUARE;
    }

    /** 按分类筛选版式列表（传入 null 返回全部 20 套）。 */
    public static List<OverlayTheme> valuesByCategory(ThemeCategory cat) {
        List<OverlayTheme> list = new ArrayList<>();
        for (OverlayTheme t : values()) {
            if (cat == null || t.category == cat) {
                list.add(t);
            }
        }
        return list;
    }

    /** 按用户选择的尺寸档位计算该版式的实际宽（dp）。 */
    public float scaledWidthDp(CardSizePreset size) {
        CardSizePreset s = size == null ? CardSizePreset.STANDARD : size;
        if (category == ThemeCategory.CLASSIC_SQUARE) {
            return s.widthDp;
        }
        return Math.round(baseWidthDp * s.scaleFactor);
    }

    /** 按用户选择的尺寸档位计算该版式的实际高（dp）。 */
    public float scaledHeightDp(CardSizePreset size) {
        CardSizePreset s = size == null ? CardSizePreset.STANDARD : size;
        if (category == ThemeCategory.CLASSIC_SQUARE) {
            return s.heightDp;
        }
        return Math.round(baseHeightDp * s.scaleFactor);
    }

    /** 计算该版式在指定尺寸档位与圆角覆写值下的最终生效圆角（dp）。 */
    public float resolveCornerDp(CardSizePreset size, int cornerDpOverride) {
        float w = scaledWidthDp(size);
        float h = scaledHeightDp(size);
        float halfMin = Math.min(w, h) * 0.5f;
        if (shapeKind == ShapeKind.CIRCLE || shapeKind == ShapeKind.FULL_PILL) {
            return halfMin;
        }
        if (shapeKind == ShapeKind.CHAMFERED_HUD) {
            return Math.min(18f, Math.max(8f, Math.round(defaultCornerDp * (size == null ? 1f : size.scaleFactor))));
        }
        if (cornerDpOverride > 0) {
            return Math.min(halfMin, Math.max(AuthConstants.CARD_CORNER_MIN_DP, cornerDpOverride));
        }
        if (category == ThemeCategory.CLASSIC_SQUARE) {
            CardSizePreset s = size == null ? CardSizePreset.STANDARD : size;
            return Math.min(halfMin, s.defaultCornerDp);
        }
        return Math.min(halfMin, Math.round(defaultCornerDp * (size == null ? 1f : size.scaleFactor)));
    }

    /** 向后兼容旧版 v1.2.0 的主题线协议名自动平滑迁移至对应新版式。 */
    public static OverlayTheme fromWire(String raw) {
        if (raw == null || raw.isEmpty()) {
            return OCEAN_PRISM;
        }
        for (OverlayTheme t : values()) {
            if (t.wireValue.equalsIgnoreCase(raw)) {
                return t;
            }
        }
        if ("aurora_ring".equalsIgnoreCase(raw)) return ORB_BADGE;
        if ("minimal_biometric".equalsIgnoreCase(raw)) return MINIMAL_CARD;
        if ("cyber_matrix".equalsIgnoreCase(raw)) return ORBIT_RADAR;
        if ("liquid_silk".equalsIgnoreCase(raw)) return LIQUID_AURORA;
        return OCEAN_PRISM;
    }
}
