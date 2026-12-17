import { Canvas, effect, reduceMotion, signal, token, View } from "nsh";
import type { AccessibilityRole, InputRef, JSX, ViewProps, ViewRef, ViewStyle } from "nsh";
import { Button, Input, Progress, Radio, Switch } from "nsh/base";
import type { Action, CategoryIcon, Density, Tone } from "../contract";
import { usePixelCenteredContent } from "./centering";
import { Icon } from "./icons";
import { LiteralInput } from "./literal-input";
import { Dot, FocusWash, KitText, StatusMark, insetFocus, readingFocus, useSpToDp, useTouchMode } from "./kit";
import type { FocusWashShape, Status, TextVariant } from "./kit";
import { launcherRipple, progressSweep } from "./motion";

export function toneClass(tone?: Tone | "faint") {
  switch (tone) {
    case "info": return "text-foreground";
    case "success": return "text-primary";
    case "warning": return "text-warning";
    case "error": return "text-destructive";
    case "faint": return "text-faint";
    default: return "text-muted-foreground";
  }
}

export const disabledInsetFocus = "group-focus-visible/disabled-control:outline-(--controller-stroke) group-focus-visible/disabled-control:-outline-offset-(--controller-stroke) group-focus-visible/disabled-control:outline-ring";
const focusedDisabledInset = "group-focus/disabled-control:outline-(--controller-stroke) group-focus/disabled-control:-outline-offset-(--controller-stroke) group-focus/disabled-control:outline-ring";
const actionInsetFocus = "group-focus-visible/launcher-action:outline-(--controller-stroke) group-focus-visible/launcher-action:-outline-offset-(--controller-stroke) group-focus-visible/launcher-action:outline-ring";
const actionInsetFocusLight = "group-focus-visible/launcher-action:outline-(--controller-stroke) group-focus-visible/launcher-action:-outline-offset-(--controller-stroke) group-focus-visible/launcher-action:outline-foreground";

export function DisabledFocusStop(props: {
  id: string;
  disabled: boolean;
  class?: string;
  target?: (node: ViewRef) => void;
  onFocusIn?: () => void;
  children: JSX.Element;
}) {
  return (
    <View
      ref={props.target}
      testID={`disabled-focus:${props.id}`}
      focusable={props.disabled}
      importantForAccessibility="no"
      onFocusIn={props.onFocusIn}
      class={`group/disabled-control ${props.class ?? ""}`}
    >
      {props.children}
    </View>
  );
}

export interface ActionTargetProps extends FocusProps {
  action: Action;
  onPress: () => void;
  class?: string;
  focusClass?: string;
  wrapperClass?: string;
  style?: ViewStyle;
  selected?: boolean;
  checked?: boolean;
  expanded?: boolean;
  role?: AccessibilityRole;
  busy?: boolean;
  hint?: string;
  label?: string;
  focusable?: boolean;
  disabledFocusable?: boolean;
  releaseFocusOnTouch?: boolean;
  allowDisabledTouchFocus?: boolean;
  disabledFocusOutline?: boolean;
  indication?: false | { shape: FocusWashShape; insideBorder?: boolean };
  elevation?: number;
  target?: (node: ViewRef) => void;
  onFocusIn?: () => void;
  onLayout?: ViewProps["onLayout"];
  children?: JSX.Element;
}

export function ActionTarget(props: ActionTargetProps) {
  const disabled = () => props.action.enabled === false;
  const canFocus = () => props.focusAllowed !== false && props.focusable !== false;
  const indication = () => props.indication !== false && !disabled() ? props.indication ?? { shape: "panel" as const } : undefined;
  const ref = useRequestedFocus(
    () => props.action,
    () => props.focus,
    () => canFocus() && !disabled(),
    { get touch() { return props.releaseFocusOnTouch ? "release" : undefined; } },
  );
  const disabledRef = useRequestedFocus(
    () => props.action,
    () => props.focus,
    () => canFocus() && disabled() && props.disabledFocusable !== false,
    // Compose requests the disabled corner again when the controller takes over from touch.
    { get touch() { return props.allowDisabledTouchFocus ? "each-mode" : undefined; } },
  );
  return (
    <DisabledFocusStop
      id={props.action.id}
      disabled={disabled() && canFocus() && props.disabledFocusable !== false}
      target={disabledRef}
      class={props.wrapperClass ?? "rounded-(--radius-panel)"}
      onFocusIn={props.onFocusIn}
    >
      <Button
        ref={(node) => { ref.set(node); props.target?.(node); }}
        testID={`action:${props.action.id}`}
        accessibilityLabel={props.action.accessibilityLabel ?? props.label ?? props.action.label}
        accessibilityHint={props.hint}
        role={props.role ?? (props.checked !== undefined ? "radio" : "button")}
        accessibilityState={props.checked === undefined ? undefined : { checked: props.checked }}
        expanded={props.expanded}
        selected={props.selected ?? false}
        disabled={disabled()}
        busy={props.busy ?? false}
        focusable={canFocus() ? undefined : false}
        android={{ ...launcherRipple(), elevation: props.elevation }}
        onLayout={props.onLayout}
        onPress={props.onPress}
        class={`group/launcher-indication ${props.focusClass ?? readingFocus} ${props.class ?? ""} ${disabled() && props.disabledFocusOutline !== false ? disabledInsetFocus : ""}`}
        style={props.style}
      >
        {props.children}
        <If when={indication()}>{paint => <FocusWash shape={paint().shape} insideBorder={paint().insideBorder} />}</If>
      </Button>
    </DisabledFocusStop>
  );
}

export type ButtonAppearance = "primary" | "secondary" | "danger" | "quiet" | "tonal" | "slim" | "text" | "link";

export interface ActionButtonProps extends FocusProps {
  action: Action;
  density: Density;
  busy?: boolean;
  selected?: boolean;
  checked?: boolean;
  /** Placement determines the geometry; appearance determines the ink and fill. */
  placement?: "row" | "navigation" | "play" | "corner" | "back" | "header";
  appearance?: ButtonAppearance;
  height?: number;
  pixelCentered?: boolean;
  cornerSize?: { height: number; minWidth: number };
  padding?: number;
  textVariant?: TextVariant;
  label?: string;
  description?: string;
  supporting?: string;
  supportingTone?: Tone | "faint";
  notes?: string[];
  status?: Status;
  statusLabel?: string;
  tone?: Tone;
  icon?: CategoryIcon;
  disclosure?: boolean | "expanded" | "collapsed";
  navigationRole?: "tab" | "button";
  news?: boolean;
  focusable?: boolean;
  onPress: () => void;
}

const pills = {
  primary: { border: "border-primary", fill: "bg-primary" },
  secondary: { border: "border-border", fill: "focus-visible:bg-raised" },
  danger: { border: "border-destructive-edge", fill: "focus-visible:bg-destructive" },
  quiet: { border: "", fill: "focus-visible:bg-raised" },
  tonal: { border: "border-tonal-edge", fill: "bg-tonal focus-visible:bg-tonal-focus" },
};

export function PaintedBorder(props: { class: string }) {
  return <View class={`pointer-events-none absolute inset-0 border ${props.class}`} importantForAccessibility="no" />;
}

export function ActionButton(props: ActionButtonProps) {
  const disabled = () => props.action.enabled === false;
  const floating = () => props.placement === "corner" || !!props.cornerSize;
  const variant = () => props.appearance ?? props.action.variant ?? (props.action.kind === "link" ? "text" : props.action.kind)
    ?? (!floating() && (props.placement === "back" || props.placement === "header") ? "quiet" : "secondary");
  const primaryCorner = () => floating() && variant() === "primary";
  const label = () => props.label ?? props.action.label;
  const description = () => props.description ?? (disabled() ? undefined : props.action.description);
  const navigation = () => props.placement === "navigation";
  const row = () => props.placement === "row" || navigation();
  const slim = () => variant() === "slim";
  const link = () => variant() === "text" || variant() === "link";
  const pill = () => !row() && !slim() && !link();
  const center = usePixelCenteredContent();
  const pixelCentered = () => pill() && props.pixelCentered;
  const textAlignment = () => pill() ? "text-center" : "";
  const main = () => props.placement === "play";
  const pillStyle = () => {
    const appearance = variant();
    if (!pill() || appearance === "slim" || appearance === "text" || appearance === "link") return undefined;
    if (disabled()) {
      return {
        border: appearance === "quiet" ? "" : "border-border",
        fill: appearance === "tonal" ? "bg-card" : primaryCorner() ? "bg-background group-focus/disabled-control:bg-raised"
          : floating() ? "bg-background group-focus-visible/disabled-control:bg-raised" : "",
      };
    }
    if (floating() && appearance !== "primary" && appearance !== "tonal") {
      return {
        border: appearance === "secondary" ? "border-input" : pills[appearance].border,
        fill: `bg-background ${pills[appearance].fill}`,
      };
    }
    return pills[appearance];
  };
  const radius = () => row() ? "rounded-(--radius-panel)" : link() ? "rounded-(--radius)" : "rounded-full";
  const pillFocusStyle = () => {
    if (disabled()) return primaryCorner() ? focusedDisabledInset : disabledInsetFocus;
    return variant() === "primary" || variant() === "danger" ? actionInsetFocusLight : actionInsetFocus;
  };
  const focusStyles = () => slim() ? radius()
    : `${radius()} ${pill() ? "" : insetFocus} ${(row() || link() || disabled()) && !props.selected ? "focus-visible:bg-raised" : ""}`;
  const slimFocusStyle = () => disabled()
    ? `group-focus-visible/disabled-control:bg-raised ${disabledInsetFocus}`
    : `group-focus-visible/launcher-action:bg-raised ${actionInsetFocus}`;
  const targetStyle = () => ({
    minHeight: props.height ?? props.cornerSize?.height ?? (row() ? 56 : main() ? 68 : variant() === "tonal" ? 56 : slim() || link() || props.placement === "header" || props.placement === "back" ? 48 : 52),
    minWidth: row() ? 0 : props.cornerSize?.minWidth ?? 48,
    paddingHorizontal: props.padding ?? (row() ? 14 : slim() ? 0 : link() ? 10 : floating() ? 24 : props.placement === "back" || props.placement === "header" ? 14 : 22),
    paddingVertical: row() ? (navigation() ? 6 : 8) : 0,
    paddingRight: navigation() ? 12 : undefined,
  });
  const ink = () => {
    if (disabled()) return "text-faint";
    if (link() || (navigation() && props.selected)) return "text-primary";
    if (!row() && variant() === "primary") return "text-primary-foreground";
    if (!row() && variant() === "danger") return "text-destructive group-focus-visible/launcher-action:text-background";
    return "text-foreground";
  };
  const detailInk = () => {
    if (disabled()) return "text-faint";
    const tone = props.tone ?? props.action.tone;
    if (!row() && variant() === "primary") return tone === "warning" ? "text-primary-warning" : "text-primary-detail";
    if (tone) return toneClass(tone);
    return row() && !navigation() && props.disclosure ? "text-primary" : "text-muted-foreground";
  };
  const textVariant = () => props.textVariant ?? (row() || link() ? "body" : slim() || props.placement === "header" ? "hint" : main() ? "play" : "button");

  return (
    <ActionTarget
      action={props.action}
      focus={props.focus}
      focusAllowed={props.focusAllowed}
      busy={props.busy}
      selected={props.selected}
      checked={props.checked}
      role={props.checked !== undefined ? "radio" : props.navigationRole ?? (props.action.kind === "link" ? "link" : "button")}
      label={label()}
      hint={description() ?? props.action.description}
      focusable={props.focusable}
      allowDisabledTouchFocus={primaryCorner()}
      disabledFocusOutline={!pill() && !slim()}
      indication={slim() ? false : { shape: row() ? "panel" : link() ? "small" : "pill" }}
      elevation={floating() && variant() === "primary" && !disabled() ? 6 : undefined}
      onPress={props.onPress}
      onLayout={pixelCentered() ? center.containerLayout : undefined}
      wrapperClass={`${row() ? "w-full" : "max-w-full"} ${radius()} ${slim() ? "" : "focus-visible:bg-raised"}`}
      focusClass={focusStyles()}
      style={targetStyle()}
      class={`group/launcher-action min-w-0 max-w-full justify-center overflow-hidden ${row() ? "w-full items-stretch" : link() ? "items-start" : "items-center"} ${pillStyle()?.fill ?? ""} ${row() && props.selected ? "bg-selection" : ""}`}
    >
      <If when={pill()}>
        <PaintedBorder class={`rounded-full ${pillStyle()?.border || "border-transparent"} ${pillFocusStyle()}`} />
      </If>
      <View class={`max-w-full flex-row items-center ${row() ? "w-full gap-3.5" : "gap-1"}`}
        onLayout={pixelCentered() ? center.contentLayout : undefined}
        style={pixelCentered() ? center.style() : undefined}>
        <If when={props.icon}>{icon =>
          <Icon name={icon()} size={navigation() ? 22 : 18} color={token(props.selected ? "primary" : "muted-foreground")} />
        }</If>
        <If when={props.checked !== undefined}><ChoiceMark checked={props.checked ?? false} disabled={disabled()} /></If>
        <View class={`min-w-0 shrink ${row() ? "flex-1 gap-0.5" : "items-center"} ${slim() ? `relative h-[30px] justify-center rounded-full px-3.5 ${slimFocusStyle()}` : ""}`}>
          <View class={`min-w-0 flex-row items-center ${props.news && !navigation() ? "gap-0.5" : ""}`}>
            <KitText variant={textVariant()} lines={row() && !navigation() ? undefined : 1} class={`shrink ${textAlignment()} ${ink()}`} style={slim() || (navigation() && props.selected) ? { fontWeight: 600 } : undefined}>{label()}</KitText>
            <If when={props.news && !navigation()}><Dot tone="warning" class="-translate-y-1" /></If>
          </View>
          <If when={description()}>
            <View class="min-w-0 max-w-full flex-row items-center gap-2">
              <If when={navigation() && props.status} else={<If when={navigation() && props.news}><Dot tone="warning" /></If>}>
                <StatusMark state={props.status ?? "pending"} label={props.statusLabel} />
              </If>
              <KitText variant={row() ? "hint" : "detail"} lines={navigation() || !row() || props.disclosure ? 1 : undefined} class={`shrink ${textAlignment()} ${detailInk()}`}>{description()}</KitText>
            </View>
          </If>
          <If when={props.supporting}>
            <KitText variant="hint" class={disabled() ? "text-faint" : toneClass(props.supportingTone)}>{props.supporting}</KitText>
          </If>
          <Each of={props.notes ?? []}>{note => <KitText variant="hint" class="text-warning">{note()}</KitText>}</Each>
          <If when={slim()}>
            <PaintedBorder class={`rounded-full ${disabled() ? "border-border group-focus-visible/disabled-control:opacity-0" : "border-input group-focus-visible/launcher-action:opacity-0"}`} />
            <If when={!disabled()}><FocusWash shape="pill" /></If>
          </If>
        </View>
        <If when={props.disclosure}>
          <Disclosure state={props.disclosure} disabled={disabled()} />
        </If>
      </View>
    </ActionTarget>
  );
}

function Disclosure(props: { state?: boolean | "expanded" | "collapsed"; disabled: boolean }) {
  return (
    <Canvas class="h-5 w-3 shrink-0" draw={(ctx) => {
      const direction = props.state === "expanded" ? -1 : props.state === "collapsed" ? 1 : 0;
      if (direction) {
        ctx.translate(6, 10);
        ctx.rotate(direction * Math.PI / 2);
        ctx.translate(-6, -10);
      }
      ctx.beginPath();
      ctx.moveTo(4, 5);
      ctx.lineTo(8, 10);
      ctx.lineTo(4, 15);
      ctx.strokeStyle = token(props.disabled ? "faint" : "primary");
      ctx.lineWidth = 1.5;
      ctx.stroke();
    }} />
  );
}

type Focus = { id: string; revision: number };

export function useRequestedFocus(
  action: () => { id: string; autofocus?: boolean } | undefined,
  focus: () => Focus | undefined,
  canFocus: () => boolean,
  options?: { touch?: "once" | "each-mode" | "release" },
) {
  const ref = signal<ViewRef>();
  const touchMode = useTouchMode();
  let handledRevision: number | undefined;
  let handledAutofocus = false;
  let handledTouchMode: boolean | undefined;
  effect(() => {
    const touch = touchMode();
    const touchPolicy = options?.touch;
    if (touchPolicy === "release") {
      // A native focus request makes its target focusable in touch mode.
      if (touch && handledTouchMode === false && handledAutofocus) ref()?.blur();
      handledTouchMode = touch;
    }
    if (touch && (touchPolicy === undefined || touchPolicy === "release")) return;
    const target = focus();
    const command = action();
    if (!command) return;
    const changedMode = touchPolicy === "each-mode" && touch !== handledTouchMode;
    const requested = target?.id === command.id && (changedMode || target.revision !== handledRevision);
    const auto = !target && command.autofocus && (changedMode || !handledAutofocus);
    const node = ref();
    if ((!requested && !auto) || !canFocus() || !node) return;
    if (requested) handledRevision = target.revision;
    handledAutofocus = true;
    handledTouchMode = touch;
    node.reveal({ vertical: "nearest", animated: false });
    node.focus();
  });
  return ref;
}

interface FocusProps {
  action?: Action;
  focus?: Focus;
  focusAllowed?: boolean;
}

export function Toggle(props: FocusProps & {
  id: string;
  label: string;
  description?: string;
  checked: boolean;
  disabled: boolean;
  density: Density;
  prominent?: boolean;
  onChange: (checked: boolean) => void;
  children?: JSX.Element;
}) {
  const ref = useRequestedFocus(() => props.action, () => props.focus, () => props.focusAllowed !== false && !props.disabled);
  const disabledRef = useRequestedFocus(() => props.action, () => props.focus, () => props.focusAllowed !== false && props.disabled);
  return (
    <View class={props.prominent ? "group/prominent-toggle mt-1.5 mb-1 rounded-(--radius-panel) bg-card" : ""}>
      <DisabledFocusStop id={props.id} disabled={props.disabled && props.focusAllowed !== false} target={disabledRef} class="w-full rounded-(--radius-panel) focus-visible:bg-raised">
        <Switch
          ref={ref}
          testID={`row:${props.id}`}
          accessibilityLabel={props.label}
          accessibilityHint={props.description}
          checked={props.checked}
          disabled={props.disabled}
          focusable={props.focusAllowed === false ? false : undefined}
          onChange={({ checked }) => props.onChange(checked)}
          android={launcherRipple()}
          class={`group/launcher-indication w-full min-w-0 flex-row-reverse items-center gap-3.5 overflow-hidden px-3.5 py-2.5 ${readingFocus} ${props.disabled ? disabledInsetFocus : ""}`}
          style={{ minHeight: 60 }}
          trackClass={`h-5 w-9 shrink-0 justify-center rounded-full ${props.checked ? "border-primary bg-primary" : "border-input"}`}
          trackStyle={{ borderWidth: 1.5, paddingLeft: 2.5 }}
          thumbClass={`size-3 rounded-full ${props.checked ? "translate-x-4 bg-primary-foreground" : "bg-muted-foreground"}`}
        >
          <View class="min-w-0 flex-1">{props.children}</View>
          <If when={!props.disabled}><FocusWash /></If>
        </Switch>
      </DisabledFocusStop>
      <If when={props.prominent}>
        <PaintedBorder class="rounded-(--radius-panel) border-border group-focus-within/prominent-toggle:opacity-0" />
      </If>
    </View>
  );
}

export type ChoicePresentation = "options" | "tinted" | "segmented" | "slim";

export function ChoiceGroup(props: { label?: string; presentation?: ChoicePresentation; compact?: boolean; class?: string; children?: JSX.Element }) {
  const appearance = () => {
    if (props.presentation === "slim") return "relative h-12 flex-row items-center gap-0.5 px-[3px]";
    if (props.presentation === "segmented") return `flex-row items-center rounded-(--radius-panel) ${props.compact ? "gap-0.5 p-0.5" : "gap-[3px] p-[3px]"}`;
    return "w-full";
  };
  // Android's directional focus moves between independent radio stops. It commits on A, after the move.
  return (
    <View role="radiogroup" accessibilityLabel={props.label} class={`${appearance()} ${props.class ?? ""}`}>
      <If when={props.presentation === "slim"}>
        <View class="absolute left-0 right-0 top-[7px] h-[34px] rounded-full border border-input" importantForAccessibility="no" />
      </If>
      {props.children}
      <If when={props.presentation === "segmented"}>
        <PaintedBorder class="rounded-(--radius-panel) border-border" />
      </If>
    </View>
  );
}

export function ChoiceMark(props: { checked: boolean; disabled?: boolean; clearer?: boolean }) {
  const ring = () => props.checked && !props.disabled ? "border-primary" : props.clearer ? (props.disabled ? "border-faint" : "border-muted-foreground") : "border-border";
  return (
    <View class={`size-5 shrink-0 items-center justify-center rounded-full ${ring()}`} style={{ borderWidth: 1.5 }} importantForAccessibility="no">
      <If when={props.checked}><View class={`size-2.5 rounded-full ${props.disabled ? "bg-faint" : "bg-primary"}`} /></If>
    </View>
  );
}

export function Choice(props: FocusProps & {
  id: string;
  label: string;
  description?: string;
  checked: boolean;
  disabled: boolean;
  density: Density;
  presentation?: ChoicePresentation;
  compact?: boolean;
  clearer?: boolean;
  disabledFocusable?: boolean;
  onSelect: () => void;
  children?: JSX.Element;
}) {
  const ref = useRequestedFocus(() => props.action, () => props.focus, () => props.focusAllowed !== false && !props.disabled);
  const slim = () => props.presentation === "slim";
  const segmented = () => props.presentation === "segmented";
  const tinted = () => props.presentation === "tinted";
  const selectedFill = () => props.checked && (segmented() || tinted());
  const appearance = () => {
    if (slim()) return "group/slim-choice h-12 min-w-0 items-center justify-center";
    if (segmented()) return "min-h-12 min-w-12 items-center justify-center rounded-(--radius) px-2";
    return `w-full min-w-0 flex-row items-center gap-3.5 rounded-(--radius-panel) px-3.5 ${tinted() ? "min-h-[52px] py-[3px]" : "min-h-[60px] py-2.5"}`;
  };
  const focusStyle = () => {
    if (slim()) return "";
    if (props.disabled) return `${disabledInsetFocus} ${selectedFill() ? "" : "group-focus-visible/disabled-control:bg-raised"}`;
    return `${insetFocus} ${selectedFill() ? "" : "focus-visible:bg-raised"}`;
  };
  const slimFocusStyle = () => props.disabled
    ? `group-focus-visible/disabled-control:bg-raised ${disabledInsetFocus}`
    : "group-focus-visible/slim-choice:bg-raised group-focus-visible/slim-choice:outline-(--controller-stroke) group-focus-visible/slim-choice:-outline-offset-(--controller-stroke) group-focus-visible/slim-choice:outline-ring";
  const ink = () => props.disabled ? "text-faint" : props.checked ? "text-primary" : "text-muted-foreground";
  return (
    <DisabledFocusStop id={props.id} disabled={props.disabled && props.focusAllowed !== false && props.disabledFocusable !== false}
      class={segmented() ? `min-w-0 rounded-(--radius) ${props.compact ? "" : "flex-1"}` : slim() ? "min-w-0 rounded-full" : "w-full rounded-(--radius-panel)"}
    >
      <Radio
        ref={ref}
        testID={`option:${props.id}`}
        accessibilityLabel={props.label}
        accessibilityHint={props.description}
        checked={props.checked}
        disabled={props.disabled}
        focusable={props.focusAllowed === false ? false : undefined}
        onChange={({ checked }) => { if (checked) props.onSelect(); }}
        android={slim() ? undefined : launcherRipple()}
        class={`group/launcher-indication ${appearance()} ${focusStyle()} ${selectedFill() ? "bg-selection" : ""}`}
      >
        <If when={slim() || segmented()} else={
          <>
            <ChoiceMark checked={props.checked} disabled={props.disabled} clearer={props.clearer} />
            {props.children}
          </>
        }>
          <View class={slim() ? `h-7 min-w-0 justify-center rounded-full px-3 ${slimFocusStyle()} ${props.checked ? "bg-raised" : ""}` : "min-w-0"}>
            <KitText variant="hint" lines={1} class={ink()} style={{ fontWeight: props.checked ? 600 : slim() ? 500 : 400, textAlign: segmented() ? "center" : undefined }}>{props.label}</KitText>
            <If when={slim() && !props.disabled}><FocusWash shape="pill" /></If>
          </View>
        </If>
        <If when={!slim() && !props.disabled}><FocusWash shape={segmented() ? "small" : "panel"} /></If>
      </Radio>
    </DisabledFocusStop>
  );
}

interface FieldProps extends FocusProps {
  id: string;
  label: string;
  value: string;
  placeholder?: string;
  prefix?: string;
  height?: number;
  maxLength?: number;
  deferKeyboard?: boolean;
  draftRevision?: number;
  invalid?: boolean;
  literalKeyboard?: boolean;
  disabled: boolean;
  density: Density;
  onChange: (value: string) => void;
  onFocused?: () => void;
  onDown?: () => void;
  onSubmit: () => void;
}

export const fieldHeight = 52;
const fieldFrame = "min-w-0 flex-row items-center rounded-(--radius-panel) bg-background px-3.5";

function FieldOutline(props: { invalid?: boolean }) {
  return (
    <View
      class={`pointer-events-none absolute inset-0 rounded-(--radius-panel) border-2 ${props.invalid ? "border-warning" : "border-primary"}`}
      importantForAccessibility="no"
    />
  );
}

export function Field(props: FieldProps) {
  const editing = signal(false);
  const defer = () => props.deferKeyboard && !props.literalKeyboard && !editing();
  const ref = useRequestedFocus(() => ({ id: props.id }), () => props.focus, () => !!defer() && props.focusAllowed !== false && !props.disabled);
  return (
    <If when={defer()} else={<InputField {...props} openKeyboard={editing()} />}>
      <Button
        ref={ref}
        testID={`input-open:${props.id}`}
        accessibilityLabel={props.label}
        accessibilityHint={props.prefix}
        accessibilityValue={{ text: props.value }}
        disabled={props.disabled || props.focusAllowed === false}
        onPress={() => editing.set(true)}
        class={`${fieldFrame} focus-visible:bg-raised`}
        style={{ height: props.height ?? fieldHeight }}
      >
        <If when={props.prefix}><FieldPrefix prefix={props.prefix} /></If>
        <KitText lines={1} class={`min-w-0 shrink ${props.value ? "text-foreground" : "text-faint"}`} style={{ fontSize: 18, fontFamily: "monospace" }}>
          {props.value || props.placeholder || props.label}
        </KitText>
        <FieldOutline invalid={props.invalid} />
      </Button>
    </If>
  );
}

function InputField(props: FieldProps & { openKeyboard: boolean }) {
  const focus = () => props.openKeyboard ? { id: props.id, revision: props.focus?.revision ?? 0 } : props.focus;
  const ref = useRequestedFocus(() => focus()?.id === props.id ? { id: props.id } : props.action, focus, () => props.focusAllowed !== false && !props.disabled, { touch: "once" });
  const spToDp = useSpToDp();
  const input = signal<InputRef>();
  let seedNode: InputRef | undefined;
  let seedRevision: number | undefined;
  effect(() => {
    const node = input();
    if (!node) return;
    const revision = props.draftRevision ?? 0;
    if (node === seedNode && revision === seedRevision) return;
    seedNode = node;
    seedRevision = revision;
    node.setSelection(props.value.length);
  });
  return (
    <View class={fieldFrame} style={{ height: props.height ?? fieldHeight }}>
      <If when={props.prefix}><FieldPrefix prefix={props.prefix} /></If>
      <If when={props.literalKeyboard} else={<Input
        ref={node => { ref.set(node); input.set(node); }}
        testID={`input:${props.id}`}
        accessibilityLabel={props.label}
        accessibilityHint={props.prefix}
        value={props.value}
        placeholder={props.placeholder}
        disabled={props.disabled || props.focusAllowed === false}
        maxLength={props.maxLength}
        autoCorrect={false}
        autoCapitalize="none"
        autoComplete="off"
        onChange={({ value }) => props.onChange(value)}
        onSubmit={props.onSubmit}
        returnKeyType="done"
        submitBehavior="submit"
        class="min-w-0 flex-1 self-stretch text-foreground"
        style={{ fontSize: spToDp(18), fontFamily: "monospace", placeholderColor: token("faint"), selectionColor: "#34b8a759", caretColor: "#80cbc4" }}
      />}>
        <LiteralInput id={props.id} label={props.label} value={props.value} placeholder={props.placeholder}
          limit={props.maxLength} draftRevision={props.draftRevision} fontDp={spToDp(18)}
          disabled={props.disabled || props.focusAllowed === false} deferKeyboard={props.deferKeyboard}
          request={focus()?.id === props.id ? focus() : undefined}
          onChange={props.onChange} onFocused={props.onFocused} onSubmit={props.onSubmit} onDown={props.onDown}
        />
      </If>
      <FieldOutline invalid={props.invalid} />
    </View>
  );
}

function FieldPrefix(props: { prefix?: string }) {
  return <KitText lines={1} class="shrink-0 text-muted-foreground" style={{ fontSize: 18, lineHeight: undefined }}>{props.prefix}</KitText>;
}

export function ProgressTrack(props: { id: string; label?: string; value?: number; tone?: Tone | "faint"; height?: number }) {
  const color = () => props.tone === "error" ? "destructive" : props.tone === "warning" ? "warning" : props.tone === "faint" ? "faint" : "primary";
  return (
    <Progress
      testID={`progress:${props.id}`}
      accessibilityLabel={props.label}
      value={props.value === undefined ? undefined : props.value * 100}
      indeterminate={props.value === undefined}
      trackClass={props.value === undefined ? "hidden" : "overflow-hidden rounded-full bg-border"}
      trackStyle={{ height: props.height ?? 6 }}
      indicatorClass={`h-full rounded-full bg-${color()}`}
    >
      <If when={props.value === undefined}>
        <If when={!reduceMotion()} else={
          <View class="w-full overflow-hidden rounded-full bg-border" style={{ height: props.height ?? 6 }}>
            <View class={`h-full w-1/4 rounded-full bg-${color()}`} />
          </View>
        }>
          <ProgressSweep id={props.id} height={props.height ?? 6} color={color()} />
        </If>
      </If>
    </Progress>
  );
}

function ProgressSweep(props: { id: string; height: number; color: "primary" | "warning" | "destructive" | "faint" }) {
  const segments = progressSweep();
  return (
    <Canvas testID={`progress-sweep:${props.id}`} class="w-full rounded-full bg-border" style={{ height: props.height }} draw={(ctx, { width, height }) => {
      ctx.fillStyle = token(props.color);
      for (const { head, tail } of segments) {
        ctx.beginPath();
        ctx.roundRect(tail.mul(width), 0, head.sub(tail).mul(width), height, height / 2);
        ctx.fill();
      }
    }} />
  );
}
