import { platform, View } from "nsh";
import type { Action } from "../contract";
import type { Commands } from "../rows";
import { ActionTarget } from "./controls";
import { AttentionDot } from "./icons";
import { insetFocus, insetFocusLight, KitText } from "./kit";

const metrics = {
  hero: { height: 68, padding: 22, text: "play" },
  companion: { height: 56, padding: 22, text: "button" },
  "without-update": { height: 48, padding: 21, text: "button" },
  foot: { height: 48, padding: 8, text: "hint" },
  link: { height: 48, padding: 10, text: "body" },
} as const;

export function PlayButton(props: {
  action: Action;
  commands: Commands;
  variant: keyof typeof metrics;
  phone?: boolean;
  badge?: string;
  minHeight?: number;
}) {
  const size = () => metrics[props.variant];
  const disabled = () => props.action.enabled === false;
  const primary = () => props.action.kind === "primary" && !disabled();
  const tonal = () => props.variant === "companion";
  const foot = () => props.variant === "foot";
  const link = () => props.variant === "link";
  const launch = () => props.variant === "hero" || tonal();
  const geometry = () => launch() ? props.phone ? "w-[280px]" : "w-[300px]" : foot() ? "flex-1" : "self-center";
  const radius = () => link() ? "rounded-(--radius)" : "rounded-full";
  const fill = () => {
    if (primary()) return "border-primary bg-primary";
    if (tonal()) return disabled() ? "border-border bg-card" : "border-tonal-edge bg-tonal focus-visible:bg-tonal-focus";
    if (foot() || link()) return "border-transparent focus-visible:bg-raised";
    return "border-border focus-visible:bg-raised";
  };
  const labelInk = () => disabled() ? "text-faint" : primary() ? "text-primary-foreground" : link() ? "text-primary" : "text-foreground";
  const detailInk = () => disabled() ? "text-faint"
    : primary() ? props.action.tone === "warning" ? "text-primary-warning" : "text-primary-detail"
    : props.action.tone === "warning" ? "text-warning" : "text-muted-foreground";
  const hint = () => props.badge ?? props.action.description;

  return (
    <ActionTarget
      action={props.action}
      focus={props.commands.focus()}
      focusAllowed={props.commands.focusAllowed()}
      releaseFocusOnTouch={!platform.desktop && props.variant === "hero" && props.action.id === "play"}
      busy={props.commands.pending() === props.action.id}
      onFocusIn={() => props.commands.focused(props.action.id)}
      onPress={() => props.commands.invoke(props.action.id)}
      hint={hint()}
      wrapperClass={`min-w-0 max-w-full ${geometry()} ${radius()}`}
      indication={link() ? { shape: "small" } : { shape: "pill", insideBorder: true }}
      focusClass={`${radius()} ${primary() ? insetFocusLight : insetFocus}`}
      class={`min-w-0 max-w-full items-center justify-center overflow-hidden ${link() ? "" : "border"} ${fill()} ${launch() || foot() ? "w-full" : ""}`}
      style={{ minHeight: props.minHeight ?? size().height, paddingHorizontal: size().padding }}
    >
      <View class="relative min-w-0 max-w-full">
        <KitText
          variant={size().text}
          lines={1}
          class={labelInk()}
          style={foot() ? { textAlign: "center", fontWeight: 500 } : { textAlign: "center" }}
        >
          {props.action.label}
        </KitText>
        <If when={props.badge}><AttentionDot /></If>
      </View>
      <If when={props.action.description}>
        <KitText variant="detail" lines={1} class={`max-w-full ${detailInk()}`} style={{ textAlign: "center" }}>
          {props.action.description}
        </KitText>
      </If>
    </ActionTarget>
  );
}
