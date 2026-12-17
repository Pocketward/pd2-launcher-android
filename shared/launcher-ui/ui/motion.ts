import { cleanup, createAnimatedValue, token } from "nsh";

export function launcherRipple() {
  return { ripple: { color: token("launcher-press"), foreground: true } };
}

/** Material's indeterminate progress cycle. All four edges run on the native animation clock. */
export function progressSweep() {
  const cycle = 1750;
  const clock = createAnimatedValue(0);
  const edge = (delay: number, duration: number) => clock.interpolate({
    inputRange: [delay, delay + duration], outputRange: [0, 1], easing: [0.3, 0, 0.8, 0.15],
  });
  const segments = [
    { head: edge(0, 1000), tail: edge(250, 1000) },
    { head: edge(650, 850), tail: edge(900, 850) },
  ];
  void clock.keyframes([0, cycle], { duration: cycle, easing: "linear", iterations: "infinite" });
  cleanup(() => clock.stop());
  return segments;
}
