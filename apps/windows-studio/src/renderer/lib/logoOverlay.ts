export type LogoPosition = 'bottom-right' | 'top-right' | 'bottom-left' | 'top-left';
export type LogoSize = 'sm' | 'md' | 'lg';

export interface StreamLogoConfig {
    position: LogoPosition;
    size: LogoSize;
    opacity: number;
    backdrop: boolean;
}

export const defaultStreamLogoConfig: StreamLogoConfig = {
    position: 'bottom-right',
    size: 'sm',
    opacity: 0.92,
    backdrop: false,
};

export const LOGO_WIDTH_PERCENT: Record<LogoSize, number> = {
    sm: 14,
    md: 19,
    lg: 25,
};

/**
 * Draws the transparent Mahanaim Gospel Ministries PNG logo directly inside
 * the video frame pixels (never outside in letterbox bars), just like a
 * broadcast watermark.
 */
export function drawChurchLogoOnCanvas(
    ctx: CanvasRenderingContext2D,
    canvasWidth: number,
    canvasHeight: number,
    logoImg: HTMLImageElement | null,
    config: StreamLogoConfig,
): void {
    if (!logoImg || !logoImg.complete || logoImg.naturalWidth === 0 || logoImg.naturalHeight === 0) {
        return;
    }

    // Scale relative to the shorter or wider edge so both landscape and portrait
    // video frames keep the logo proportional and cleanly inside the picture.
    const refWidth = Math.min(canvasWidth, Math.round(canvasHeight * (16 / 9)));
    const widthRatio = (LOGO_WIDTH_PERCENT[config.size] ?? 14) / 100;
    const drawW = Math.max(48, Math.round(refWidth * widthRatio));
    const drawH = Math.max(24, Math.round((drawW * logoImg.naturalHeight) / logoImg.naturalWidth));

    const marginX = Math.max(10, Math.round(canvasWidth * 0.022));
    const marginY = Math.max(10, Math.round(canvasHeight * 0.025));

    const padX = config.backdrop ? Math.max(8, Math.round(drawW * 0.07)) : 0;
    const padY = config.backdrop ? Math.max(5, Math.round(drawH * 0.09)) : 0;
    const boxW = drawW + padX * 2;
    const boxH = drawH + padY * 2;

    const isRight = config.position.endsWith('right');
    const isBottom = config.position.startsWith('bottom');
    const x = isRight ? canvasWidth - marginX - boxW : marginX;
    const y = isBottom ? canvasHeight - marginY - boxH : marginY;

    ctx.save();
    ctx.filter = 'none';
    ctx.globalAlpha = Math.max(0.2, Math.min(1, config.opacity));

    if (config.backdrop) {
        const radius = Math.max(8, Math.round(boxH * 0.16));
        ctx.fillStyle = 'rgba(255, 255, 255, 0.85)';
        ctx.shadowColor = 'rgba(0, 0, 0, 0.32)';
        ctx.shadowBlur = 10;
        ctx.shadowOffsetY = 2;

        ctx.beginPath();
        ctx.moveTo(x + radius, y);
        ctx.lineTo(x + boxW - radius, y);
        ctx.quadraticCurveTo(x + boxW, y, x + boxW, y + radius);
        ctx.lineTo(x + boxW, y + boxH - radius);
        ctx.quadraticCurveTo(x + boxW, y + boxH, x + boxW - radius, y + boxH);
        ctx.lineTo(x + radius, y + boxH);
        ctx.quadraticCurveTo(x, y + boxH, x, y + boxH - radius);
        ctx.lineTo(x, y + radius);
        ctx.quadraticCurveTo(x, y, x + radius, y);
        ctx.closePath();
        ctx.fill();

        ctx.shadowColor = 'transparent';
        ctx.shadowBlur = 0;
        ctx.shadowOffsetY = 0;
    } else {
        // Pure background-less transparent PNG with a subtle edge shadow for clarity.
        ctx.shadowColor = 'rgba(0, 0, 0, 0.28)';
        ctx.shadowBlur = 4;
        ctx.shadowOffsetX = 0;
        ctx.shadowOffsetY = 1;
    }

    ctx.drawImage(logoImg, x + padX, y + padY, drawW, drawH);
    ctx.restore();
}
