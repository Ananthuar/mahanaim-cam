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
    backdrop: true,
};

export const LOGO_WIDTH_PERCENT: Record<LogoSize, number> = {
    sm: 11,
    md: 15,
    lg: 20,
};

/**
 * Draws the minimal Mahanaim Gospel Ministries logo onto a 2D video canvas
 * (used for OBS Media Source /video, Virtual Camera, Snapshots, and Recordings).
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

    const widthRatio = (LOGO_WIDTH_PERCENT[config.size] ?? 11) / 100;
    const drawW = Math.round(canvasWidth * widthRatio);
    const drawH = Math.round((drawW * logoImg.naturalHeight) / logoImg.naturalWidth);

    const margin = Math.max(12, Math.round(canvasWidth * 0.02));
    const padX = config.backdrop ? Math.max(8, Math.round(drawW * 0.07)) : 0;
    const padY = config.backdrop ? Math.max(5, Math.round(drawH * 0.09)) : 0;
    const boxW = drawW + padX * 2;
    const boxH = drawH + padY * 2;

    const isRight = config.position.endsWith('right');
    const isBottom = config.position.startsWith('bottom');
    const x = isRight ? canvasWidth - margin - boxW : margin;
    const y = isBottom ? canvasHeight - margin - boxH : margin;

    ctx.save();
    ctx.filter = 'none';
    ctx.globalAlpha = Math.max(0.2, Math.min(1, config.opacity));

    if (config.backdrop) {
        const radius = Math.max(8, Math.round(boxH * 0.16));
        ctx.fillStyle = 'rgba(255, 255, 255, 0.88)';
        ctx.shadowColor = 'rgba(0, 0, 0, 0.35)';
        ctx.shadowBlur = 12;
        ctx.shadowOffsetY = 3;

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
    }

    ctx.drawImage(logoImg, x + padX, y + padY, drawW, drawH);
    ctx.restore();
}
