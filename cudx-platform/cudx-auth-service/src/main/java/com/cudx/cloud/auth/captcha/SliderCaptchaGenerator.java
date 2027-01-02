package com.cudx.cloud.auth.captcha;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.GeneralPath;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 自托管行为式滑块拼图渲染器。
 * <p>
 * 基于标准 Java2D 程序化动态生成多主题渐变几何背景与带凹凸耳的拼图缺口，
 * 每次生成的纹理、光晕与几何元素均随机变化，防止攻击者通过固定背景图库做像素差分破解，
 * 且零外部图片与第三方网络依赖，天然支持纯内网私有化部署。
 */
@Component
public class SliderCaptchaGenerator {

    /** 拼图画布标准宽度（像素） */
    public static final int CANVAS_WIDTH = 320;

    /** 拼图画布标准高度（像素） */
    public static final int CANVAS_HEIGHT = 160;

    /** 拼图滑块基础主体边长（像素） */
    public static final int PIECE_BODY = 44;

    /** 拼图凸耳半径（像素） */
    private static final int TAB_RADIUS = 8;

    /** 拼图完整渲染区域尺寸（主体 + 右凸耳 + 描边留白） */
    public static final int SLIDER_SIZE = PIECE_BODY + TAB_RADIUS * 2;

    /** 缺口允许的最左 X 坐标（保证滑块有足够拖动距离） */
    private static final int MIN_TARGET_X = 96;

    /** 缺口允许的最右 X 坐标 */
    private static final int MAX_TARGET_X = CANVAS_WIDTH - SLIDER_SIZE - 16;

    /** 缺口允许的最上 Y 坐标 */
    private static final int MIN_TARGET_Y = 18;

    /** 缺口允许的最下 Y 坐标 */
    private static final int MAX_TARGET_Y = CANVAS_HEIGHT - SLIDER_SIZE - 18;

    /** 多套现代感渐变配色方案（起止背景色 + 强调色） */
    private static final Color[][] PALETTES = new Color[][]{
            {new Color(22, 34, 62), new Color(36, 78, 134), new Color(72, 168, 248), new Color(110, 224, 210)},
            {new Color(28, 39, 54), new Color(46, 92, 108), new Color(64, 188, 174), new Color(156, 222, 180)},
            {new Color(38, 28, 66), new Color(84, 56, 138), new Color(148, 114, 244), new Color(242, 138, 190)},
            {new Color(34, 42, 58), new Color(68, 86, 118), new Color(244, 162, 89), new Color(238, 116, 102)},
            {new Color(18, 48, 56), new Color(28, 104, 114), new Color(82, 198, 214), new Color(186, 236, 194)},
            {new Color(44, 34, 48), new Color(108, 64, 92), new Color(234, 136, 122), new Color(248, 202, 134)}
    };

    private final SecureRandom random = new SecureRandom();

    static {
        // 确保服务器无图形界面环境下 Java2D 正常渲染
        System.setProperty("java.awt.headless", "true");
    }

    /**
     * 拼图渲染结果。
     *
     * @param backgroundImage 带缺口的背景图（PNG Base64 Data URI）
     * @param sliderImage     透明底拼图滑块图（PNG Base64 Data URI）
     * @param targetX         缺口真实 X 坐标（仅服务端保存，严禁返回给前端）
     * @param sliderY         缺口 Y 坐标（前端用于垂直对齐滑块）
     * @param canvasWidth     画布宽度
     * @param canvasHeight    画布高度
     * @param sliderSize      滑块图片尺寸（正方形）
     */
    public record GeneratedPuzzle(
            String backgroundImage,
            String sliderImage,
            int targetX,
            int sliderY,
            int canvasWidth,
            int canvasHeight,
            int sliderSize
    ) {
    }

    /**
     * 随机生成一组新的滑块拼图背景与滑块图。
     *
     * @return 生成的拼图数据
     */
    public GeneratedPuzzle generate() {
        BufferedImage source = renderBackground();
        int targetX = MIN_TARGET_X + random.nextInt(MAX_TARGET_X - MIN_TARGET_X + 1);
        int targetY = MIN_TARGET_Y + random.nextInt(MAX_TARGET_Y - MIN_TARGET_Y + 1);

        Shape localPieceShape = buildPuzzlePieceShape();
        BufferedImage slider = extractSliderPiece(source, localPieceShape, targetX, targetY);
        BufferedImage backgroundWithHole = punchHoleOnBackground(source, localPieceShape, targetX, targetY);

        return new GeneratedPuzzle(
                encodePngDataUri(backgroundWithHole),
                encodePngDataUri(slider),
                targetX,
                targetY,
                CANVAS_WIDTH,
                CANVAS_HEIGHT,
                SLIDER_SIZE
        );
    }

    /**
     * 程序化绘制带随机几何图形、网格与光晕的抽象背景图。
     *
     * @return 原始背景图
     */
    private BufferedImage renderBackground() {
        BufferedImage image = new BufferedImage(CANVAS_WIDTH, CANVAS_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            applyQualityHints(g);
            Color[] palette = PALETTES[random.nextInt(PALETTES.length)];

            // 1. 主渐变背景
            GradientPaint bgPaint = new GradientPaint(
                    0, 0, palette[0],
                    CANVAS_WIDTH, CANVAS_HEIGHT, palette[1]
            );
            g.setPaint(bgPaint);
            g.fillRect(0, 0, CANVAS_WIDTH, CANVAS_HEIGHT);

            // 2. 随机柔光圆形光斑
            for (int i = 0; i < 6; i++) {
                Color accent = i % 2 == 0 ? palette[2] : palette[3];
                int radius = 32 + random.nextInt(64);
                int cx = random.nextInt(CANVAS_WIDTH + 40) - 20;
                int cy = random.nextInt(CANVAS_HEIGHT + 40) - 20;
                g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 40 + random.nextInt(45)));
                g.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
            }

            // 3. 随机装饰曲线波浪（增加局部纹理辨识度，方便人类对齐、干扰算法边缘检测）
            g.setStroke(new BasicStroke(2.0f));
            for (int i = 0; i < 4; i++) {
                Color lineColor = i % 2 == 0 ? palette[2] : palette[3];
                g.setColor(new Color(lineColor.getRed(), lineColor.getGreen(), lineColor.getBlue(), 95));
                GeneralPath wave = new GeneralPath();
                double startY = 20 + random.nextInt(CANVAS_HEIGHT - 40);
                wave.moveTo(0, startY);
                wave.curveTo(
                        CANVAS_WIDTH * 0.33, startY + (random.nextInt(60) - 30),
                        CANVAS_WIDTH * 0.66, startY + (random.nextInt(60) - 30),
                        CANVAS_WIDTH, 20 + random.nextInt(CANVAS_HEIGHT - 40)
                );
                g.draw(wave);
            }

            // 4. 随机半透明多边形与细网格碎片（增强纹理丰富度）
            for (int i = 0; i < 10; i++) {
                int x = random.nextInt(CANVAS_WIDTH - 24);
                int y = random.nextInt(CANVAS_HEIGHT - 24);
                int w = 14 + random.nextInt(28);
                int h = 14 + random.nextInt(28);
                Color c = i % 3 == 0 ? Color.WHITE : palette[2 + (i % 2)];
                g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 32 + random.nextInt(38)));
                if (i % 2 == 0) {
                    g.fill(new RoundRectangle2D.Double(x, y, w, h, 8, 8));
                } else {
                    g.setStroke(new BasicStroke(1.4f));
                    g.draw(new RoundRectangle2D.Double(x, y, w, h, 6, 6));
                }
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    /**
     * 构建以滑块局部坐标 {@code (0, 0)} 为原点的标准拼图轮廓（主体圆角矩形 + 顶部/右侧凸耳）。
     *
     * @return 拼图轮廓形状
     */
    private Shape buildPuzzlePieceShape() {
        double bodyX = TAB_RADIUS;
        double bodyY = TAB_RADIUS;
        Area piece = new Area(new RoundRectangle2D.Double(bodyX, bodyY, PIECE_BODY, PIECE_BODY, 6, 6));

        // 顶部凸耳
        double topCx = bodyX + PIECE_BODY / 2.0;
        double topCy = bodyY;
        piece.add(new Area(new Ellipse2D.Double(
                topCx - TAB_RADIUS, topCy - TAB_RADIUS, TAB_RADIUS * 2.0, TAB_RADIUS * 2.0
        )));

        // 右侧凸耳
        double rightCx = bodyX + PIECE_BODY;
        double rightCy = bodyY + PIECE_BODY / 2.0;
        piece.add(new Area(new Ellipse2D.Double(
                rightCx - TAB_RADIUS, rightCy - TAB_RADIUS, TAB_RADIUS * 2.0, TAB_RADIUS * 2.0
        )));

        // 左侧凹槽
        double leftCx = bodyX;
        double leftCy = bodyY + PIECE_BODY / 2.0;
        piece.subtract(new Area(new Ellipse2D.Double(
                leftCx - TAB_RADIUS + 1.0, leftCy - TAB_RADIUS + 1.0,
                (TAB_RADIUS - 1.0) * 2.0, (TAB_RADIUS - 1.0) * 2.0
        )));

        return piece;
    }

    /**
     * 从原图裁切出透明底的拼图滑块，并添加白色高亮描边以提升视觉立体感。
     *
     * @param source          原背景图
     * @param localPieceShape 局部拼图轮廓
     * @param targetX         裁切起始 X 坐标
     * @param targetY         裁切起始 Y 坐标
     * @return 滑块图像
     */
    private BufferedImage extractSliderPiece(
            BufferedImage source,
            Shape localPieceShape,
            int targetX,
            int targetY
    ) {
        BufferedImage slider = new BufferedImage(SLIDER_SIZE, SLIDER_SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = slider.createGraphics();
        try {
            applyQualityHints(g);
            g.setClip(localPieceShape);
            g.drawImage(source, -targetX, -targetY, null);

            // 解除裁切后绘制清晰高亮边缘与外框，让滑块在暗/亮底图上均清晰可见
            g.setClip(null);
            g.setColor(new Color(0, 0, 0, 90));
            g.setStroke(new BasicStroke(2.6f));
            g.draw(localPieceShape);

            g.setColor(new Color(255, 255, 255, 230));
            g.setStroke(new BasicStroke(1.5f));
            g.draw(localPieceShape);
        } finally {
            g.dispose();
        }
        return slider;
    }

    /**
     * 在原背景图的指定位置绘制半透明深色缺口与轮廓线。
     *
     * @param source          原背景图
     * @param localPieceShape 局部拼图轮廓
     * @param targetX         缺口 X 坐标
     * @param targetY         缺口 Y 坐标
     * @return 带缺口的背景图
     */
    private BufferedImage punchHoleOnBackground(
            BufferedImage source,
            Shape localPieceShape,
            int targetX,
            int targetY
    ) {
        BufferedImage result = new BufferedImage(CANVAS_WIDTH, CANVAS_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            applyQualityHints(g);
            g.drawImage(source, 0, 0, null);
            g.translate(targetX, targetY);

            g.setComposite(AlphaComposite.SrcOver);
            g.setColor(new Color(12, 18, 30, 150));
            g.fill(localPieceShape);

            g.setColor(new Color(255, 255, 255, 190));
            g.setStroke(new BasicStroke(1.6f));
            g.draw(localPieceShape);
        } finally {
            g.dispose();
        }
        return result;
    }

    /**
     * 为 {@link Graphics2D} 启用抗锯齿与高质量渲染参数。
     *
     * @param g 图形绘制上下文
     */
    private void applyQualityHints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    /**
     * 将图像编码为 PNG Base64 Data URI。
     *
     * @param image 待编码图像
     * @return {@code data:image/png;base64,...} 字符串
     */
    private String encodePngDataUri(BufferedImage image) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (IOException ex) {
            throw new UncheckedIOException("人机验证拼图 PNG 编码失败", ex);
        }
    }
}
