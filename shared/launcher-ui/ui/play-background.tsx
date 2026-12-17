import { Canvas, nativeComponent, platform, token } from "nsh";

const Lattice = nativeComponent("pd2-play-lattice", { props: [] });

export function PlayBackground() {
  if (platform.desktop) {
    return (
      <Canvas
        testID="play:lattice"
        class="pointer-events-none absolute inset-0"
        focusable={false}
        importantForAccessibility="no-hide-descendants"
        draw={(context, { width, height }) => {
          const x = width / 2;
          const y = height / 2;
          const radius = Math.max(width, height) * 0.7;
          if (radius === 0) return;
          const glow = context.createRadialGradient(x, y, 0, x, y, radius);
          glow.addColorStop(0, token("play-glow"));
          glow.addColorStop(1, token("play-glow-clear"));
          context.fillStyle = glow;
          context.fillRect(0, 0, width, height);

          const step = 18;
          const dot = 0.9;
          context.fillStyle = token("play-lattice");
          context.beginPath();
          for (let row = step / 2; row < height; row += step) {
            for (let column = step / 2; column < width; column += step) {
              context.moveTo(column + dot, row);
              context.arc(column, row, dot, 0, 2 * Math.PI);
            }
          }
          context.fill();
        }}
      />
    );
  }
  return (
    <Lattice
      testID="play:lattice"
      class="pointer-events-none absolute inset-0"
      focusable={false}
      importantForAccessibility="no-hide-descendants"
    />
  );
}
