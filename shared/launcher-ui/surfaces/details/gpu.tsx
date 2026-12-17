import { cleanup, effect, keymap, Scroll, signal, View } from "nsh";
import type { ViewRef } from "nsh";
import type { ActionRow } from "../../contract";
import type { Commands } from "../../rows";
import { ChoiceMark } from "../../ui/controls";
import { GroupLabel, KitText, Rule } from "../../ui/kit";
import type { SurfaceProps } from "../types";
import { actionRow, DetailTarget, InUseTag } from "./controls";

function DriverRadio(props: { row: ActionRow; commands: Commands; nested?: boolean; parent?: boolean; target?: (node: ViewRef) => void }) {
  const disabled = () => props.row.action.enabled === false;
  return (
    <DetailTarget
      action={props.row.action}
      commands={props.commands}
      checked={props.row.checked ?? false}
      disabledFocusable={props.row.focusable}
      target={props.target}
      hint={props.row.description}
      wrapperClass="w-full rounded-(--radius-panel)"
      class={`w-full flex-row items-center gap-3.5 px-3.5 ${props.nested ? "min-h-12 py-1" : `min-h-[60px] pt-2.5 ${props.parent ? "pb-1" : "pb-2.5"}`}`}
    >
      <ChoiceMark checked={props.row.checked ?? false} disabled={disabled()} clearer />
      <View class="min-w-0 flex-1 gap-0.5">
        <View class="flex-row items-center gap-2">
          <KitText class={`min-w-0 shrink ${disabled() ? "text-faint" : ""}`}>{props.row.action.label}</KitText>
          <If when={props.row.value}>{value => <InUseTag value={value()} disabled={disabled()} />}</If>
        </View>
        <If when={props.row.description}>
          <KitText variant="hint" class={disabled() ? "text-faint" : "text-muted-foreground"}>{props.row.description}</KitText>
        </If>
      </View>
    </DetailTarget>
  );
}

export function DriverPage(props: Pick<SurfaceProps, "screen" | "commands">) {
  const section = () => props.screen.sections.find(section => section.id === "driver");
  const choices = () => section()?.rows.filter(actionRow) ?? [];
  const ways = () => choices().filter(row => row.id.startsWith("phone-way-"));
  const drivers = () => choices().filter(row => !row.id.startsWith("phone-way-"));
  const warning = () => section()?.rows.find(row => row.id === "route-note");
  const wayTargets = new Map<string, ViewRef>();
  const phoneFocused = signal(false);
  effect(() => {
    const pickedWay = ways().find(way => way.checked);
    if (!phoneFocused() || !pickedWay) return;
    const dispose = keymap.bind("arrowdown", () => {
      const target = wayTargets.get(pickedWay.id);
      target?.reveal({ vertical: "nearest", animated: false });
      target?.focus();
    }, { forFocus: true });
    cleanup(dispose);
  });
  return (
    <Scroll class="min-h-0 w-full flex-1" contentClass="items-center" testID="pane:settings-gpu" scrollbar={false}>
      <View class="w-full max-w-[560px] px-2 pb-6">
        <GroupLabel inset={14} top={8}>{section()?.title}</GroupLabel>
        <KitText variant="hint" class="px-3.5 pb-1 text-muted-foreground">{section()?.description}</KitText>
        <If when={warning()}>
          <KitText variant="hint" class="px-3.5 pb-1 text-warning">{warning()?.label}</KitText>
        </If>
        <View role="radiogroup">
          <Each of={drivers()} key={row => row.id}>
            {(row, index) => (
              <View>
                <If when={index() > 0}><Rule inset={14} /></If>
                <View onFocusIn={() => { if (row().id === "driver-phone") phoneFocused.set(true); }} onFocusOut={() => { if (row().id === "driver-phone") phoneFocused.set(false); }}>
                  <DriverRadio row={row()} commands={props.commands} parent={row().id === "driver-phone" && ways().length > 0} />
                </View>
                <If when={row().id === "driver-phone" && ways().length > 0}>
                  <View role="radiogroup" class="gap-2 pb-3 pl-[34px]">
                    <Each of={ways()} key={way => way.id}>
                      {way => <DriverRadio row={way()} commands={props.commands} target={node => wayTargets.set(way().id, node)} nested />}
                    </Each>
                  </View>
                </If>
              </View>
            )}
          </Each>
        </View>
      </View>
    </Scroll>
  );
}
