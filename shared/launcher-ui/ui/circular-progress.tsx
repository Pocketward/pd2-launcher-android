import { Canvas, cleanup, createAnimatedValue, effect, lifecycle, reduceMotion, token } from "nsh";

const turn = 2 * Math.PI;
const cycle = 6000;
const shortest = 0.10 * turn;
const longest = 0.87 * turn;

/** The Material circular indicator grows, recedes, and makes four quick quarter turns per cycle. */
export function CircularProgress(props: { size: number; strokeWidth: number }) {
  const clock = createAnimatedValue(0);
  const rotation = clock.mul(3 * turn / cycle).add(clock.interpolate({
    inputRange: [0, 300, 1500, 1800, 3000, 3300, 4500, 4800, cycle],
    outputRange: [0, 1, 1, 2, 2, 3, 3, 4, 4].map(quarters => quarters * turn / 4),
  }));
  const growth = clock.interpolate({ inputRange: [0, 3000], outputRange: [shortest, longest] });
  const recession = clock.interpolate({ inputRange: [3000, cycle], outputRange: [0, longest - shortest], easing: [0.2, 0, 0, 1] });
  const sweep = growth.sub(recession);

  effect(() => {
    if (reduceMotion() || lifecycle() === "background") return;
    void clock.keyframes([0, cycle], { duration: cycle, easing: "linear", iterations: "infinite" });
    cleanup(() => clock.set(0));
  });

  return (
    <Canvas
      class="shrink-0"
      style={{ width: props.size, height: props.size }}
      importantForAccessibility="no"
      draw={ctx => {
        const half = props.size / 2;
        const radius = half - props.strokeWidth / 2;
        const gapAngle = (4 + props.strokeWidth) / half;
        const gap = sweep.interpolate({ inputRange: [0, gapAngle], outputRange: [0, gapAngle] });
        const arcEnd = rotation.add(sweep);
        ctx.lineWidth = props.strokeWidth;
        ctx.lineCap = "round";
        ctx.beginPath();
        ctx.arc(half, half, radius, arcEnd.add(gap), rotation.add(turn).sub(gap));
        ctx.strokeStyle = token("border");
        ctx.stroke();
        ctx.beginPath();
        ctx.arc(half, half, radius, rotation, arcEnd);
        ctx.strokeStyle = token("primary");
        ctx.stroke();
      }}
    />
  );
}
