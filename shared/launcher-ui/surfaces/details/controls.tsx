import { token, View } from "nsh";
import type { JSX, ViewRef } from "nsh";
import type { Action, ActionRow, Row, Screen } from "../../contract";
import type { Commands } from "../../rows";
import { ActionTarget, disabledInsetFocus } from "../../ui/controls";
import type { ActionTargetProps } from "../../ui/controls";
import { Icon } from "../../ui/icons";
import { insetFocus, insetFocusLight, KitText, Rule } from "../../ui/kit";
import { WindowHeader } from "../../ui/window-header";

const rowFocus = `rounded-(--radius-panel) ${insetFocus}`;

export function actionRow(row: Row): row is ActionRow {
  return row.kind === "action";
}

export function textRow(row: Row): row is Extract<Row, { kind: "text" }> {
  return row.kind === "text";
}

export function DetailTarget(props: {
  action: Action;
  commands: Commands;
  class: string;
  focusClass?: string;
  wrapperClass?: string;
  selected?: boolean;
  checked?: boolean;
  disabledFocusable?: boolean;
  disabledFocusOutline?: boolean;
  indication?: ActionTargetProps["indication"];
  hint?: string;
  floating?: boolean;
  target?: (node: ViewRef) => void;
  children?: JSX.Element;
}) {
  return (
    <ActionTarget
      action={props.action}
      class={props.class}
      focusClass={props.focusClass ?? `${rowFocus} ${props.selected ? "bg-selection focus-visible:bg-selection" : "focus-visible:bg-raised group-focus-visible/disabled-control:bg-raised"}`}
      wrapperClass={props.wrapperClass}
      style={props.floating ? { boxShadow: `0 2px 6px ${token("scrim")}` } : undefined}
      checked={props.checked}
      selected={props.selected}
      role={props.checked === undefined ? "button" : "radio"}
      disabledFocusable={props.disabledFocusable}
      disabledFocusOutline={props.disabledFocusOutline}
      indication={props.indication}
      target={props.target}
      focus={props.commands.focus()}
      focusable={props.commands.focusAllowed()}
      focusAllowed={props.commands.focusAllowed()}
      busy={props.commands.pending() === props.action.id}
      hint={props.hint}
      onFocusIn={() => props.commands.focused(props.action.id)}
      onPress={() => props.commands.invoke(props.action.id)}
    >
      {props.children}
    </ActionTarget>
  );
}

export function DetailButton(props: {
  action: Action;
  commands: Commands;
  placement: "back" | "dialog" | "empty" | "corner";
  phone?: boolean;
}) {
  const primary = () => props.action.kind === "primary";
  const disabled = () => props.action.enabled === false;
  const corner = () => props.placement === "corner";
  const dimensions = () => corner() ? (props.phone ? "min-h-[52px] min-w-[148px]" : "min-h-12 min-w-[132px]")
    : "min-h-12 min-w-12";
  // Compose's drawn border does not take space from the label's inset.
  const padding = () => corner() ? "px-[23px]" : props.placement === "dialog" ? "px-[17px]" : props.placement === "back" ? "px-[13px]" : "px-[21px]";
  const face = () => disabled() ? `border-border bg-background group-focus-visible/disabled-control:bg-raised ${disabledInsetFocus}`
    : primary() ? "border-primary bg-primary"
    : props.placement === "empty" ? "border-border" : "border-transparent";
  const focus = () => primary() && !disabled() ? insetFocusLight : `focus-visible:bg-raised ${insetFocus}`;
  return (
    <DetailTarget
      action={props.action}
      commands={props.commands}
      focusClass={focus()}
      indication={{ shape: "pill", insideBorder: true }}
      wrapperClass="max-w-full rounded-full"
      disabledFocusOutline={false}
      floating={corner() && primary() && !disabled()}
      class={`max-w-full items-center justify-center rounded-full border ${dimensions()} ${padding()} ${face()}`}
    >
      <KitText variant="button" lines={1} class={`text-center ${disabled() ? "text-faint" : primary() ? "text-primary-foreground" : ""}`}>
        {props.placement === "back" ? `‹ ${props.action.label}` : props.action.label}
      </KitText>
    </DetailTarget>
  );
}

export function TextLink(props: { action: Action; commands: Commands; external?: boolean }) {
  return (
    <DetailTarget
      action={props.action}
      commands={props.commands}
      wrapperClass="max-w-full rounded-(--radius)"
      focusClass={`rounded-(--radius) focus-visible:bg-raised ${insetFocus}`}
      indication={{ shape: "small" }}
      class="min-h-12 max-w-full flex-row items-center gap-1 px-2.5"
    >
      <KitText lines={1} class="min-w-0 shrink text-primary">{props.action.label}</KitText>
      <If when={props.external}><Icon name="external" size={15} color={token("primary")} /></If>
    </DetailTarget>
  );
}

export function DetailHeader(props: { screen: Screen; commands: Commands }) {
  return (
    <View class="shrink-0">
      <WindowHeader class="min-h-14 flex-row items-center px-2">
        <If when={props.screen.back}>
          {back => <DetailButton action={back()} commands={props.commands} placement="back" />}
        </If>
        <KitText variant="title" role="heading" class="ml-1 min-w-0 flex-1">{props.screen.title}</KitText>
        <Each of={props.screen.headerActions ?? []} key={action => action.id}>
          {action => <TextLink action={action()} commands={props.commands} external />}
        </Each>
      </WindowHeader>
      <Rule />
    </View>
  );
}

export function InUseTag(props: { value: string; onTint?: boolean; focusTint?: boolean; disabled?: boolean }) {
  return (
    <View
      class={`shrink-0 rounded-full px-2 py-px ${props.onTint ? "bg-background" : "bg-selection"} ${props.focusTint ? "group-focus-visible/details-marker:bg-background" : ""}`}
      style={props.disabled ? { backgroundColor: `${token("faint")}29` } : undefined}
    >
      <KitText variant="label" lines={1} class={props.disabled ? "text-faint" : "text-primary"}>{props.value}</KitText>
    </View>
  );
}
