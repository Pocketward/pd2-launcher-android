import { context, platform, Text, View } from "nsh";
import type { AccessibilityRole, JSX, TextProps, TextStyle, ViewStyle } from "nsh";
import type { Viewport } from "../contract";
import { CircularProgress } from "./circular-progress";

const type = {
  title: { fontSize: 22, lineHeight: 28, fontWeight: 600, letterSpacing: -0.2 },
  pageTitle: { fontSize: 18, lineHeight: 24, fontWeight: 600, letterSpacing: -0.2 },
  intro: { fontSize: 14, lineHeight: 19 },
  body: { fontSize: 14, lineHeight: 19 },
  hint: { fontSize: 13, lineHeight: 17 },
  label: { fontSize: 11, lineHeight: 15, fontWeight: 500, letterSpacing: 0.8 },
  button: { fontSize: 15, fontWeight: 600, letterSpacing: 0.2 },
  glyph: { fontSize: 12, lineHeight: 14, fontWeight: 700 },
  brand: { fontSize: 13, fontWeight: 700, letterSpacing: 2 },
  figure: { fontSize: 40, lineHeight: 44, fontWeight: 300, letterSpacing: -0.8 },
  play: { fontSize: 22, fontWeight: 700, letterSpacing: 2 },
  detail: { fontSize: 12, lineHeight: 15, fontWeight: 500 },
} satisfies Record<string, TextStyle>;

export type TextVariant = keyof typeof type;

const typography = context<() => Viewport | undefined>(() => undefined);

export function TypographyProvider(props: { viewport: () => Viewport | undefined; children?: JSX.Element }) {
  return <typography.Provider value={props.viewport}>{props.children}</typography.Provider>;
}

export function useSpToDp() {
  const viewport = typography();
  return (sp: number) => viewport()?.sp?.[sp] ?? sp;
}

export function useTouchMode() {
  const viewport = typography();
  return () => viewport()?.touchMode === true;
}

function textStyle(variant: TextVariant, lines: number | undefined, overrides: TextStyle | undefined, viewport: Viewport | undefined): TextStyle {
  const style: TextStyle = { fontFamily: platform.os === "linux" ? "Roboto" : "sans-serif", ...type[variant], numberOfLines: lines, ...overrides };
  const fontSize = style.fontSize;
  const sp = viewport?.sp;
  const resolvedSize = typeof fontSize === "number" ? sp?.[fontSize] ?? fontSize : fontSize;
  style.fontSize = resolvedSize;
  if (typeof style.letterSpacing === "number") style.letterSpacing = sp?.[style.letterSpacing] ?? style.letterSpacing;
  if (style.numberOfLines === 1) {
    style.lineHeight = 0;
    return style;
  }
  if (typeof fontSize !== "number" || typeof resolvedSize !== "number" || !style.lineHeight) return style;
  const lineHeight = style.lineHeight;
  style.lineHeight = viewport && viewport.fontScale <= 1.05
    ? sp?.[lineHeight] ?? lineHeight
    : lineHeight * resolvedSize / fontSize;
  const density = viewport?.density;
  const naturalHeight = viewport?.textMetrics?.[`${fontSize}:${style.fontWeight ?? 400}`];
  if (!density || naturalHeight === undefined) return style;

  // Compose trims the first and last lines to the font box. Native Shell centers
  // the font in every line, so remove just the extra outer leading from layout.
  const linePixels = Math.ceil(style.lineHeight * density - 0.00001);
  const extra = linePixels - naturalHeight;
  const above = Math.trunc(extra / 2);
  const top = style.marginTop ?? style.marginVertical ?? style.margin;
  const bottom = style.marginBottom ?? style.marginVertical ?? style.margin;
  style.lineHeight = linePixels / density;
  if (top === undefined || typeof top === "number") style.marginTop = (top ?? 0) - above / density;
  if (bottom === undefined || typeof bottom === "number") style.marginBottom = (bottom ?? 0) - (extra - above) / density;
  return style;
}

export function KitText(props: {
  variant?: TextVariant;
  children?: JSX.Element;
  class?: string;
  lines?: number;
  role?: AccessibilityRole | "heading";
  style?: TextStyle;
  testID?: string;
  onLayout?: TextProps["onLayout"];
}) {
  const viewport = typography();
  return (
    <Text
      class={`text-foreground ${props.class ?? ""}`}
      allowFontScaling={viewport()?.sp ? false : undefined}
      style={textStyle(props.variant ?? "body", props.lines, props.style, viewport())}
      role={props.role === "heading" ? "header" : props.role}
      testID={props.testID}
      onLayout={props.onLayout}
    >{props.children}</Text>
  );
}

export function GroupLabel(props: { children?: string; top?: number; bottom?: number; inset?: number; class?: string }) {
  return (
    <View
      class="min-w-0 self-stretch"
      style={{ paddingTop: props.top ?? 16, paddingBottom: props.bottom ?? 6, paddingHorizontal: props.inset ?? 0 }}
    >
      <KitText variant="label" role="header" class={`min-w-0 w-full text-primary ${props.class ?? ""}`}>
        {props.children?.toUpperCase()}
      </KitText>
    </View>
  );
}

export function Rule(props: { vertical?: boolean; inset?: number; class?: string; testID?: string }) {
  return (
    <View
      testID={props.testID}
      class={`shrink-0 bg-border ${props.vertical ? "w-px" : "h-px"} ${props.class ?? ""}`}
      style={props.vertical ? { marginVertical: props.inset } : { marginHorizontal: props.inset }}
      importantForAccessibility="no"
    />
  );
}

export function Panel(props: { children?: JSX.Element; padding?: number; class?: string; style?: ViewStyle }) {
  return (
    <View class={`relative min-w-0 rounded-(--radius-panel) bg-card ${props.class ?? ""}`} style={{ padding: props.padding ?? 16, ...props.style }}>
      {props.children}
      <View class="pointer-events-none absolute inset-0 rounded-(--radius-panel) border border-border" importantForAccessibility="no" />
    </View>
  );
}

export type Status = "ok" | "warning" | "error" | "pending" | "working" | "waiting";

export function Dot(props: { tone?: "success" | "warning" | "error"; class?: string }) {
  const color = () => props.tone === "warning" ? "bg-warning" : props.tone === "error" ? "bg-destructive" : "bg-primary";
  return <View class={`size-2 shrink-0 rounded-full ${color()} ${props.class ?? ""}`} importantForAccessibility="no" />;
}

export function KeyCap(props: { children?: JSX.Element; selected?: boolean; class?: string }) {
  return (
    <View class={`h-[30px] min-w-10 items-center justify-center rounded-(--radius) border px-2 ${props.selected ? "border-primary bg-primary" : "border-border bg-raised"} ${props.class ?? ""}`}>
      <KitText variant="glyph" lines={1} class={props.selected ? "text-primary-foreground" : ""}>{props.children}</KitText>
    </View>
  );
}

export function StatusMark(props: { state: Status; label?: string; dim?: boolean }) {
  const spinning = () => props.state === "working" || (props.state === "pending" && !props.dim);
  const ring = () => props.state === "waiting" || props.state === "pending";
  return (
    <View class="size-2.5 shrink-0 items-center justify-center" accessible={!!props.label} accessibilityLabel={props.label}>
      <If when={spinning()} else={
        <If when={ring()} else={<Dot tone={props.state === "warning" || props.state === "error" ? props.state : "success"} />}>
          <View class={`size-2 items-center justify-center rounded-full border ${props.state === "waiting" ? "border-primary" : "border-faint"}`}>
            <If when={props.state === "waiting"}><View class="size-1 rounded-full bg-primary" /></If>
          </View>
        </If>
      }>
        <CircularProgress size={10} strokeWidth={1.5} />
      </If>
    </View>
  );
}

export const insetFocus = "focus-visible:outline-(--controller-stroke) focus-visible:-outline-offset-(--controller-stroke) focus-visible:outline-ring";
export const insetFocusLight = "focus-visible:outline-(--controller-stroke) focus-visible:-outline-offset-(--controller-stroke) focus-visible:outline-foreground";
export const readingFocus = `rounded-(--radius-panel) focus-visible:bg-raised ${insetFocus}`;

const focusWashShapes = {
  panel: "rounded-[calc(var(--radius-panel)-var(--controller-stroke))]",
  small: "rounded-[calc(var(--radius)-var(--controller-stroke))]",
  preview: "rounded-[calc(6px-var(--controller-stroke))]",
  pill: "rounded-full",
  rectangle: "",
} as const;

export type FocusWashShape = keyof typeof focusWashShapes;

/** Material's focused state covers the control and its ink inside the authored outline. */
export function FocusWash(props: { shape?: FocusWashShape; insideBorder?: boolean }) {
  const inset = () => props.shape === "rectangle" ? "inset-0"
    : props.insideBorder ? "inset-[calc(var(--controller-stroke)-1px)]" : "inset-(--controller-stroke)";
  const interaction = platform.desktop
    ? "group-hover/launcher-indication:bg-launcher-hover group-active/launcher-indication:bg-launcher-press"
    : "";
  return <View
    testID="focus-wash"
    importantForAccessibility="no"
    class={`pointer-events-none absolute ${inset()} ${focusWashShapes[props.shape ?? "panel"]} ${interaction} group-focus-visible/launcher-indication:bg-controller-wash`}
  />;
}

export function FocusBorder(props: { class?: string }) {
  return (
    <View
      importantForAccessibility="no"
      class={`pointer-events-none absolute inset-0 ${props.class ?? "rounded-(--radius-panel)"} group-focus-visible/launcher-focus:outline-(--controller-stroke) group-focus-visible/launcher-focus:-outline-offset-(--controller-stroke) group-focus-visible/launcher-focus:outline-ring`}
    />
  );
}

export function Banner(props: {
  children?: JSX.Element;
  action?: JSX.Element;
  tone?: "info" | "success" | "warning" | "error";
  focusable?: boolean;
  class?: string;
  testID?: string;
}) {
  const edge = () => props.tone === "error" ? "bg-destructive" : props.tone === "info" || props.tone === "success" ? "bg-primary" : "bg-warning";
  return (
    <View
      testID={props.testID}
      focusable={props.focusable !== false && !props.action}
      class={`group/launcher-focus min-h-14 w-full flex-row items-center gap-2.5 overflow-hidden rounded-(--radius-panel) bg-raised py-2 pl-3.5 pr-1.5 ${props.class ?? ""}`}
    >
      <View class={`absolute bottom-0 left-0 top-0 w-[3px] ${edge()}`} importantForAccessibility="no" />
      <KitText variant="hint" class="min-w-0 flex-1">{props.children}</KitText>
      {props.action}
      <FocusBorder />
    </View>
  );
}
