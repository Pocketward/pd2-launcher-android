import { effect, pixelRatio, setTheme } from "nsh";
import theme from "../theme.json";

export function useControllerStrokeTheme(density = pixelRatio) {
  const tokens = theme.cssVars.theme;
  const defaultStroke = tokens["controller-stroke"];
  let appliedStroke = defaultStroke;
  effect(() => {
    const ratio = density();
    // Android Compose rounds Modifier.border up to a whole device pixel.
    const stroke = Math.ceil(defaultStroke * ratio) / ratio;
    if (stroke === appliedStroke) return;
    setTheme(stroke === defaultStroke ? null : {
      ...theme,
      cssVars: { ...theme.cssVars, theme: { ...tokens, "controller-stroke": stroke } },
    });
    appliedStroke = stroke;
  });
}
