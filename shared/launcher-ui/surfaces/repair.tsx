import { platform, Scroll, signal, token, View } from "nsh";
import type { JSX } from "nsh";
import type { Action, ActionRow, ChoicesRow, Dialog, Row, RowStatus, Section } from "../contract";
import type { Commands } from "../rows";
import { ActionButton, ActionTarget, Choice, ChoiceGroup, ProgressTrack, toneClass } from "../ui/controls";
import type { ActionTargetProps } from "../ui/controls";
import { Icon } from "../ui/icons";
import { Banner, GroupLabel, insetFocus, KeyCap, KitText, Panel, readingFocus, Rule, StatusMark } from "../ui/kit";
import type { Status } from "../ui/kit";
import { WindowHeader } from "../ui/window-header";
import { DetailButton } from "./details/controls";
import { FlowScaffold } from "./scaffold";
import type { SurfaceProps } from "./types";

function ControlTarget(props: Omit<ActionTargetProps, "onPress" | "onFocusIn"> & { commands: Commands }) {
  return (
    <ActionTarget
      action={props.action}
      focus={props.commands.focus()}
      focusAllowed={props.commands.focusAllowed()}
      busy={props.commands.pending() === props.action.id}
      class={props.class}
      focusClass={props.focusClass}
      indication={props.indication}
      label={props.label}
      role={props.role}
      selected={props.selected}
      checked={props.checked}
      onFocusIn={() => props.commands.focused(props.action.id)}
      onPress={() => props.commands.invoke(props.action.id)}
    >{props.children}</ActionTarget>
  );
}

function SmallAction(props: { action: Action; commands: Commands; quiet?: boolean; link?: boolean; padding?: number }) {
  return (
    <View onFocusIn={() => props.commands.focused(props.action.id)}>
      <ActionButton
        action={props.action}
        focus={props.commands.focus()}
        focusAllowed={props.commands.focusAllowed()}
        busy={props.commands.pending() === props.action.id}
        onPress={() => props.commands.invoke(props.action.id)}
        density={props.commands.density}
        appearance={props.link ? "text" : props.quiet ? "quiet" : undefined}
        height={48} padding={props.padding ?? (props.link ? 10 : 18)}
      />
    </View>
  );
}

function mark(status: RowStatus): Status {
  switch (status) {
    case "done": return "ok";
    case "paused": return "warning";
    case "failed": return "error";
    default: return status;
  }
}

function Evidence(props: {
  id: string;
  label?: string;
  details?: string[];
  status: RowStatus;
  statusLabel?: string;
  dim?: boolean;
  value?: string;
  action?: JSX.Element;
  focusAllowed: boolean;
}) {
  const detailInk = () => props.status === "error" || props.status === "warning" ? "text-foreground"
    : props.dim ? "text-faint" : "text-muted-foreground";
  return (
    <View testID={`row:${props.id}`} focusable={!props.action && props.focusAllowed}
      class={`min-h-14 w-full flex-row items-center gap-3.5 px-1 py-2 ${readingFocus}`}>
      <StatusMark state={mark(props.status)} label={props.statusLabel} dim={props.dim} />
      <View class="min-w-0 flex-1 gap-0.5">
        <KitText class={props.dim ? "text-faint" : "text-foreground"}>{props.label}</KitText>
        <Each of={props.details ?? []}>{detail => <KitText variant="hint" class={detailInk()}>{detail()}</KitText>}</Each>
      </View>
      <If when={props.value}><KitText variant="hint" class="text-muted-foreground">{props.value}</KitText></If>
      {props.action}
    </View>
  );
}

function textParts(row: Row | undefined): string[] {
  return row?.kind === "text" && row.value ? [row.value] : [];
}

function FileEvidence(props: { section: Section; commands: Commands }) {
  const primary = () => props.section.rows[0];
  const progress = () => props.section.rows.find((row): row is Extract<Row, {kind: "progress"}> => row.kind === "progress");
  const parts = () => props.section.rows.filter(row => row.kind === "text" && row.id !== primary()?.id && row.id !== "pd2-offline").flatMap(textParts);
  const offline = () => textParts(props.section.rows.find(row => row.id === "pd2-offline"))[0];
  const advice = () => props.section.rows.find((row): row is ActionRow => row.kind === "action" && row.id === "game-files-advice");
  return (
    <View>
      <If when={primary()}>{first => {
        const row = () => first() as Extract<Row, { kind: "text" | "action" }>;
        const details = () => [...(row().kind === "action" && row().description ? [row().description!] : textParts(row())), ...parts()];
        return <Evidence id={row().id} label={row().label} status={row().status ?? "pending"} statusLabel={row().statusLabel}
          details={details()} dim={row().dim} value={progress()?.valueLabel} focusAllowed={props.commands.focusAllowed()}
          action={row().kind === "action" ? <SmallAction action={(row() as ActionRow).action} commands={props.commands} quiet={row().id !== "game-files-open"} /> : undefined} />;
      }}</If>
      <If when={progress()}>{bar => <View class="pb-2 pl-7 pr-1"><ProgressTrack id={bar().id} label={bar().valueLabel} value={bar().value} /></View>}</If>
      <If when={offline()}>
        <View focusable={props.commands.focusAllowed()} class={`pb-2 pl-7 pr-1 pt-1 ${readingFocus}`}>
          <KitText variant="hint" class="text-muted-foreground">{offline()}</KitText>
        </View>
      </If>
      <If when={advice()}>{note =>
        <Banner class="my-2" action={<SmallAction action={note().action} commands={props.commands} quiet />}>{note().description}</Banner>
      }</If>
    </View>
  );
}

function RepairBody(props: SurfaceProps) {
  return (
    <Each of={props.screen.sections} key={section => section.id}>
      {section => {
        switch (section().id) {
          case "notices":
            return <Each of={section().rows} key={row => row.id}>{item => {
              const row = item();
              if (row.kind === "action") return row.id === "refusal"
                ? <Banner class="my-2" tone="error" action={<SmallAction action={row.action} commands={props.commands} quiet />}>{row.label}</Banner>
                : <View class="mb-2 items-start"><SmallAction action={row.action} commands={props.commands} /></View>;
              return <Banner class="my-2" focusable={props.commands.focusAllowed()} tone={row.id === "repair-confirm" ? "error" : "info"}>{textParts(item())[0]}</Banner>;
            }}</Each>;
          case "game-files":
            return <><Rule /><FileEvidence section={section()} commands={props.commands} /></>;
          case "wait":
            return <View focusable={props.commands.focusAllowed()} class={`px-1 py-2 ${readingFocus}`}>
              <KitText variant="hint" class="text-muted-foreground">{textParts(section().rows[0])[0]}</KitText>
            </View>;
          case "support":
            return <><Rule /><Each of={section().rows.filter((row): row is ActionRow => row.kind === "action")} key={row => row.id}>
              {row => <View class="items-start">
                <SmallAction action={row().action} commands={props.commands} link />
                <If when={row().description}><KitText variant="hint" class={`px-2.5 ${toneClass(row().tone)}`}>{row().description}</KitText></If>
              </View>}
            </Each></>;
          default:
            return <Each of={section().rows.filter((row): row is Extract<Row, {kind: "text"}> => row.kind === "text")} key={row => row.id}>
              {(row, index) => <>
                <If when={section().id === "installation-status" && index() > 0}><Rule /></If>
                <Evidence id={row().id} label={row().label} details={textParts(row())} status={row().status ?? "pending"}
                  statusLabel={row().statusLabel} dim={row().dim} focusAllowed={props.commands.focusAllowed()} />
              </>}
            </Each>;
        }
      }}
    </Each>
  );
}

function ModeWords(props: { description?: string; chord?: string; class?: string }) {
  return (
    <View class={`gap-2 ${props.class ?? ""}`}>
      <KitText variant="hint" class="text-muted-foreground">{props.description}</KitText>
      <KitText variant="hint" class="text-muted-foreground">{props.chord}</KitText>
    </View>
  );
}

function ModeRow(props: { row: ActionRow; commands: Commands }) {
  return <ControlTarget action={props.row.action} commands={props.commands} role="tab" selected={props.row.selected}
    class={`min-h-12 flex-row items-center py-1 pl-3.5 pr-2.5 ${props.row.selected ? "bg-selection focus-visible:bg-selection" : ""}`}>
    <KitText class={`min-w-0 flex-1 ${props.row.selected ? "font-semibold text-primary" : "font-medium"}`}>{props.row.action.label}</KitText>
  </ControlTarget>;
}

function ControlLink(props: { row: ActionRow; commands: Commands }) {
  return (
    <ControlTarget action={props.row.action} commands={props.commands}
      class="min-h-12 flex-row items-center gap-3 py-1 pl-3.5 pr-[9px]"
      label={props.row.value ? `${props.row.action.label}, ${props.row.value}` : props.row.action.label}>
      <KitText class="min-w-0 flex-1">{props.row.action.label}</KitText>
      <If when={props.row.value}><KitText>{props.row.value}</KitText></If>
      <Icon name="chevron-right" size={20} color={token("muted-foreground")} />
    </ControlTarget>
  );
}

function Touch(props: { row: ChoicesRow; commands: Commands }) {
  return (
    <View class="min-h-12 flex-row items-center gap-2 pl-3.5 pr-[9px]"
      onFocusIn={() => props.commands.focused(props.row.action.id)}>
      <KitText class="min-w-0 flex-1">{props.row.label}</KitText>
      <ChoiceGroup presentation="segmented" compact label={props.row.label}>
        <Each of={props.row.options} key={option => option.id}>{option =>
          <Choice
            id={`${props.row.id}:${option().id}`}
            label={option().label}
            checked={option().id === props.row.value}
            disabled={option().enabled === false || props.row.action.enabled === false}
            action={option().id === props.row.value ? props.row.action : undefined}
            focus={props.commands.focus()}
            focusAllowed={props.commands.focusAllowed()}
            density={props.commands.density}
            presentation="segmented"
            compact
            onSelect={() => props.commands.invoke(props.row.action.id, option().id)}
          />
        }</Each>
      </ChoiceGroup>
    </View>
  );
}

function BindingRow(props: { row: ActionRow; commands: Commands }) {
  return (
    <ControlTarget action={props.row.action} commands={props.commands}
      label={`${props.row.action.label}, ${props.row.value}`} class="min-h-12 flex-row items-center gap-2.5 py-1 pl-1.5 pr-[9px]">
      <KeyCap class="min-w-11">{props.row.cap ?? props.row.label}</KeyCap>
      <KitText variant="hint" class={`min-w-0 flex-1 ${toneClass(props.row.tone)}`}>{props.row.value}</KitText>
      <Icon name="chevron-right" size={20} color={token("muted-foreground")} />
    </ControlTarget>
  );
}

const clusterLayout = [
  [["face", "shoulders", "dpad", "sticks", "menu"]],
  [["face", "shoulders"], ["dpad", "sticks", "menu"]],
  [["face"], ["shoulders"], ["dpad", "sticks", "menu"]],
];

function bindingColumns(width: number, column: number) {
  const count = width >= column * 3 + 24 ? 3 : width >= column * 2 + 12 ? 2 : 1;
  return clusterLayout[count - 1];
}

function LauncherControls(props: SurfaceProps) {
  const [room, optionHeight, bindingsWidth, bindingsHeight, bindingsContent, offset] =
    [signal(0), signal(0), signal(0), signal(0), signal(0), signal(0)];
  const insets = () => props.screen.viewport?.insets;
  const options = () => props.screen.sections.find(section => section.id === "control-options");
  const option = (id: string) => options()?.rows.find(row => row.id === id);
  const modes = () => options()?.rows.filter((row): row is ActionRow => row.kind === "action" && row.id.startsWith("controller-mode-")) ?? [];
  const links = () => options()?.rows.filter((row): row is ActionRow => row.kind === "action" && !row.id.startsWith("controller-mode-")) ?? [];
  const mode = () => modes().find(row => row.selected);
  const chord = () => option("controller-chord")?.description;
  const touch = () => {
    const row = option("controller-touch");
    return row?.kind === "choices" ? row : undefined;
  };
  const left = () => room() >= optionHeight() + 16 + (props.screen.controls?.leftHintHeight ?? 100);
  const scrollable = () => offset() + bindingsHeight() + 1 < bindingsContent();
  const columns = () => bindingColumns(bindingsWidth(), props.screen.controls?.bindingWidth ?? 170);
  const cluster = (id: string) => props.screen.sections.find(section => section.id === `bindings-${id}`);
  const desktop = platform.os === "linux";
  const heading = () => <KitText variant="title" role="header">{props.screen.title}</KitText>;
  const closeButton = () => (
    <If when={props.screen.back}>{close =>
      <ControlTarget action={close()} commands={props.commands} class="size-12 items-center justify-center"
        indication={{ shape: "pill" }}
        focusClass={`rounded-full focus-visible:bg-raised ${insetFocus}`}>
        <Icon name="close" size={24} color={token("foreground")} />
      </ControlTarget>
    }</If>
  );
  return (
    <View class="min-h-0 flex-1 bg-scrim" style={{
      paddingTop: (insets()?.top ?? 0) + 8,
      paddingRight: (insets()?.right ?? 0) + 8,
      paddingBottom: (insets()?.bottom ?? 0) + 8,
      paddingLeft: (insets()?.left ?? 0) + 8,
    }}>
      <Panel class={desktop ? "min-h-0 flex-1" : "min-h-0 flex-1 flex-row"} padding={0}>
        <If when={desktop}>
          <WindowHeader class="min-h-12 flex-row items-center gap-1 px-2">
            <If when={props.screen.back}>{back =>
              <DetailButton action={{ ...back(), label: "Back" }} commands={props.commands} placement="back" />
            }</If>
            {heading()}
          </WindowHeader>
        </If>
        <View class="min-h-0 min-w-0 flex-1 pb-3 pl-3 pt-1">
          <If when={!desktop}>
            <View class="min-h-12 justify-center pl-1">{heading()}</View>
          </If>
          <View class="mt-1 min-h-0 min-w-0 flex-1 flex-row" onLayout={({ bounds }) => room.set(bounds.size.height)}>
            <View class="min-h-0 max-w-[60%] shrink-0" style={{ width: props.screen.controls?.leftWidth ?? 200 }}>
              <Scroll testID="controls:options" class="min-h-0 flex-1" scrollbar={false}>
                <View onLayout={({ bounds }) => optionHeight.set(bounds.size.height)}>
                  <GroupLabel top={8} bottom={4} inset={4}>{options()?.title}</GroupLabel>
                  <Each of={modes()} key={row => row.id}>{row => <ModeRow row={row()} commands={props.commands} />}</Each>
                  <Rule class="my-1.5" />
                  <If when={links()[0]}>{row => <ControlLink row={row()} commands={props.commands} />}</If>
                  <If when={touch()}>{row => <Touch row={row()} commands={props.commands} />}</If>
                  <If when={links()[1]}>{row => <ControlLink row={row()} commands={props.commands} />}</If>
                </View>
                <If when={left()}>
                  <ModeWords description={mode()?.description} chord={chord()} class="mt-4 px-3.5" />
                </If>
              </Scroll>
            </View>
            <Rule vertical class="ml-2 mr-1" />
            <View class="min-h-0 min-w-0 flex-1">
              <View class="min-h-12 justify-center pl-1">
                <KitText variant="button" role="header">{mode()?.action.label}</KitText>
              </View>
              <View class="relative min-h-0 flex-1" onLayout={({ bounds }) => {
                bindingsWidth.set(bounds.size.width);
                bindingsHeight.set(bounds.size.height);
              }}>
                <Scroll testID="controls:bindings" class="min-h-0 flex-1" scrollbar={false}
                  onScroll={event => offset.set(event.offset.y)}>
                  <View class="pb-3" onLayout={({ bounds }) => bindingsContent.set(bounds.size.height)}>
                    <If when={left()} else={<ModeWords description={mode()?.description} chord={chord()} class="px-1 pb-1 pt-1.5" />}>
                      <View class="h-1" />
                    </If>
                    <View class="flex-row gap-3" testID={`controls:columns-${columns().length}`}>
                      <Each of={columns()} key={ids => ids[0]}>{ids =>
                        <View class="min-w-0 flex-1">
                          <Each of={ids()}>{id => <If when={cluster(id())}>{group => <>
                            <GroupLabel top={10} bottom={4} inset={4}>{group().title}</GroupLabel>
                            <Each of={group().rows.filter((row): row is ActionRow => row.kind === "action")} key={row => row.id}>
                              {row => <BindingRow row={row()} commands={props.commands} />}
                            </Each>
                          </>}</If>}</Each>
                        </View>
                      }</Each>
                    </View>
                  </View>
                </Scroll>
                <If when={scrollable()}>
                  <View class="pointer-events-none absolute inset-x-0 bottom-0 h-10" importantForAccessibility="no"
                    style={{ backgroundImage: `linear-gradient(to bottom, ${token("card-fade-clear")}, ${token("card")})` }} />
                </If>
              </View>
            </View>
          </View>
        </View>
        <If when={!desktop}>
          <Rule vertical inset={12} class="ml-2 mr-1" />
          {closeButton()}
        </If>
      </Panel>
    </View>
  );
}

function bindingGroups(rows: Row[] = []) {
  const groups: { id: string; label?: string; rows: ActionRow[][] }[] = [];
  for (const row of rows) {
    if (row.kind === "text") {
      groups.push({ id: row.id, label: row.label, rows: [] });
    } else if (row.kind === "action") {
      const group = groups[groups.length - 1];
      if (!group) continue;
      const line = group.rows[group.rows.length - 1];
      if (line?.length === 1) line.push(row);
      else group.rows.push([row]);
    }
  }
  return groups;
}

export function BindingDialogBody(props: { dialog: Dialog; commands: Commands }) {
  return (
    <>
      <View class="min-h-14 flex-row items-center pl-4 pr-1">
        <If when={props.dialog.cap}><KeyCap>{props.dialog.cap}</KeyCap></If>
        <View class="min-w-0 flex-1 pl-3">
          <KitText role="header">{props.dialog.title}</KitText>
          <KitText variant="hint" class="text-muted-foreground">{props.dialog.message}</KitText>
        </View>
        <If when={props.dialog.dismiss}>{done =>
          <SmallAction action={done()} commands={props.commands} quiet padding={14} />
        }</If>
      </View>
      <Rule />
      <Scroll class="min-h-0 flex-1" scrollbar={false} testID="binding:choices">
        <View class="p-1.5">
          <Each of={bindingGroups(props.dialog.rows)} key={group => group.id}>{group => <>
            <GroupLabel inset={10}>{group().label}</GroupLabel>
            <Each of={group().rows} key={line => line[0].id}>{line =>
              <View class="flex-row gap-1">
                <Each of={line()} key={row => row.id}>{row =>
                  <View class="min-w-0 flex-1">
                    <ControlTarget action={row().action} commands={props.commands} role="radio"
                      checked={row().selected ?? false} selected={row().selected}
                      class={`min-h-12 flex-row items-center gap-2.5 px-2.5 ${row().selected ? "bg-selection" : ""}`}>
                      <View class="w-14 shrink-0">
                        <If when={row().cap}><KeyCap selected={row().selected} class="w-full">{row().cap}</KeyCap></If>
                      </View>
                      <KitText variant="hint" class={`min-w-0 flex-1 ${row().selected ? "text-primary" : ""}`}>{row().label}</KitText>
                    </ControlTarget>
                  </View>
                }</Each>
                <If when={line().length === 1}><View class="min-w-0 flex-1" /></If>
              </View>
            }</Each>
          </>}</Each>
        </View>
      </Scroll>
    </>
  );
}

export function RepairSurface(props: SurfaceProps) {
  return (
    <If when={props.screen.id === "launcher-controls"} else={
      <FlowScaffold screen={props.screen} store={props.store} commands={props.commands} drafts={props.drafts}>
        <RepairBody screen={props.screen} store={props.store} commands={props.commands} drafts={props.drafts} />
      </FlowScaffold>
    }>
      <LauncherControls screen={props.screen} store={props.store} commands={props.commands} drafts={props.drafts} />
    </If>
  );
}
