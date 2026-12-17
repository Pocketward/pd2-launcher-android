import { View } from "nsh";
import type { Action, ActionRow, ActionValue, Density, InputRow, Row, RowStatus, TextRow } from "./contract";
import type { Drafts } from "./screen-store";
import { ActionButton, ActionTarget, Choice, ChoiceGroup, Field, ProgressTrack, Toggle, toneClass } from "./ui/controls";
import type { ActionButtonProps, ChoicePresentation } from "./ui/controls";
import { Banner, KeyCap, KitText, Rule, StatusMark, readingFocus } from "./ui/kit";
import type { Status } from "./ui/kit";

export interface Commands {
  density: Density;
  pending: () => string | undefined;
  focus: () => { id: string; revision: number } | undefined;
  focusAllowed: () => boolean;
  invoke: (id: string, value?: ActionValue) => void;
  focused: (id: string) => void;
}

const marks: Record<RowStatus, Status> = {
  done: "ok", warning: "warning", error: "error", failed: "error",
  pending: "pending", paused: "warning", working: "working", waiting: "waiting",
};

type ButtonOptions = Pick<ActionButtonProps,
  "placement" | "appearance" | "height" | "cornerSize" | "padding" | "textVariant" | "disclosure" | "navigationRole" | "news" | "focusable">;

export function CommandButton(props: ButtonOptions & { action: Action; commands: Commands; row?: ActionRow; selected?: boolean }) {
  const navigation = () => props.placement === "navigation";
  const row = () => props.row;
  const status = () => {
    const value = row()?.status;
    return value ? marks[value] : undefined;
  };
  const description = () => row()?.value ?? row()?.description;
  const supporting = () => row()?.value ? row()?.description : undefined;
  return (
    <View class={props.placement === "row" || navigation() ? "w-full" : "max-w-full"} onFocusIn={() => props.commands.focused(props.action.id)}>
      <ActionButton
        action={props.action}
        density={props.commands.density}
        placement={props.placement}
        appearance={props.appearance}
        height={props.height ?? row()?.minHeight}
        cornerSize={props.cornerSize}
        padding={props.padding}
        textVariant={props.textVariant}
        label={row()?.label}
        busy={props.commands.pending() === props.action.id}
        selected={props.selected ?? row()?.selected}
        checked={row()?.checked ?? (row()?.presentation === "select" ? row()?.selected : undefined)}
        focus={props.commands.focus()}
        focusAllowed={props.commands.focusAllowed()}
        focusable={props.focusable ?? row()?.focusable}
        description={description()}
        supporting={supporting()}
        supportingTone={row()?.descriptionTone}
        notes={row()?.notes}
        status={status()}
        statusLabel={row()?.statusLabel}
        tone={row()?.tone}
        icon={row()?.icon}
        news={props.news ?? row()?.news}
        disclosure={props.disclosure ?? (row()?.presentation === "open" || (row()?.presentation === "expand" && "collapsed"))}
        navigationRole={props.navigationRole}
        onPress={() => props.commands.invoke(props.action.id)}
      />
      <If when={props.action.description && props.action.enabled === false && !description()}>
        <KitText variant="hint" class={toneClass(props.action.tone)}>{props.action.description}</KitText>
      </If>
    </View>
  );
}

export function Rows(props: {
  rows: Row[];
  commands: Commands;
  drafts: Drafts;
  submit?: Action;
  ruled?: boolean;
  rulesBefore?: readonly string[];
  ruleInset?: number;
}) {
  return (
    <Each of={props.rows} key={row => `${row.kind}:${row.id}`}>
      {(row, index) => (
        <>
          <If when={props.rulesBefore?.includes(row().id) ?? (props.ruled && index() > 0)}>
            <Rule inset={props.ruleInset ?? 14} testID={`rule-before:${row().id}`} />
          </If>
          <RowView row={row()} commands={props.commands} drafts={props.drafts} submit={props.submit} />
        </>
      )}
    </Each>
  );
}

export function InputRowView(props: { row: InputRow; commands: Commands; drafts: Drafts; submit?: Action; showLabel?: boolean }) {
  const row = () => props.row;
  function submit() {
    const action = row().action ?? props.submit;
    if (action) props.commands.invoke(action.id);
  }

  return (
    <View class="gap-1.5">
      <If when={props.showLabel !== false}><KitText>{row().label}</KitText></If>
      <View onFocusIn={() => props.commands.focused(row().id)}>
        <Field
          id={row().id}
          label={row().label}
          value={props.drafts.value(row())}
          placeholder={row().placeholder}
          prefix={row().prefix}
          maxLength={row().maxLength}
          deferKeyboard={row().deferKeyboard}
          density={props.commands.density}
          disabled={row().action?.enabled === false}
          action={row().action}
          focus={props.commands.focus()}
          focusAllowed={props.commands.focusAllowed()}
          onChange={(value) => props.drafts.set(row(), value)}
          onSubmit={submit}
        />
      </View>
      <If when={row().description}><KitText variant="hint" class="text-muted-foreground">{row().description}</KitText></If>
      <If when={row().action}>{action => <CommandButton action={action()} commands={props.commands} />}</If>
    </View>
  );
}

function StatusLine(props: { row: TextRow | ActionRow; commands?: Commands }) {
  const row = () => props.row;
  const mark = () => marks[row().status ?? "pending"];
  const button = () => row().kind === "action" ? (row() as ActionRow).action : undefined;
  const detailInk = () => row().dim ? "text-faint" : mark() === "error" || mark() === "warning" ? "text-foreground" : "text-muted-foreground";
  return (
    <>
      <View focusable={!button() && props.commands?.focusAllowed() !== false} class={`min-h-14 w-full flex-row items-center gap-3.5 px-1 py-2 ${readingFocus}`} testID={`row:${row().id}`}>
        <StatusMark state={mark()} label={row().statusLabel} dim={row().dim} />
        <View class="min-w-0 flex-1 gap-0.5">
          <If when={row().label}><KitText class={row().dim ? "text-faint" : ""}>{row().label}</KitText></If>
          <If when={row().description}><KitText variant="hint" class={detailInk()}>{row().description}</KitText></If>
        </View>
        <If when={row().value}><KitText variant="hint" class={row().dim ? "text-faint" : toneClass(row().tone)}>{row().value}</KitText></If>
        <If when={button() && props.commands}>
          <CommandButton action={button()!} commands={props.commands!} height={44} padding={18} />
        </If>
      </View>
      <If when={row().progress !== undefined}>
        <View class="mb-2.5 ml-[38px] mr-1"><ProgressTrack id={row().id} label={row().label} value={row().progress} height={3} /></View>
      </If>
    </>
  );
}

function TextLine(props: { row: TextRow; commands: Commands }) {
  const row = () => props.row;
  return (
    <If when={row().presentation === "status" || row().status} else={
      <If when={row().presentation === "banner"} else={
        <View testID={`row:${row().id}`} class="gap-0.5 px-3.5 py-2">
          <If when={row().label}>
            <KitText class={!row().value && row().tone ? toneClass(row().tone) : "text-foreground"}>{row().label}</KitText>
          </If>
          <If when={row().value}><KitText variant="hint" class={toneClass(row().tone)}>{row().value}</KitText></If>
          <If when={row().description}><KitText variant="hint" class="text-muted-foreground">{row().description}</KitText></If>
        </View>
      }>
        <Banner tone={row().tone} focusable={props.commands.focusAllowed()} testID={`row:${row().id}`}>{row().label ?? row().description}</Banner>
      </If>
    }>
      <StatusLine row={row()} commands={props.commands} />
    </If>
  );
}

function MiscActionRow(props: { row: ActionRow; commands: Commands }) {
  const row = () => props.row;
  const action = () => row().action;
  const enabled = () => action().enabled !== false;
  const textInk = () => enabled() ? "text-foreground" : "text-faint";
  const secondaryInk = () => enabled() ? row().descriptionTone === "faint" ? "text-faint" : toneClass(row().descriptionTone) : "text-faint";
  const accessory = () => row().accessory;
  return (
    <If when={row().presentation === "note-action"} else={
      <If when={row().status} else={
        <If when={row().presentation === "inline" || row().presentation === "expand" || row().cap} else={
          <If when={row().presentation === "inline-action" || (row().label && row().label !== action().label)} else={
            <View class="min-w-0 flex-row items-center">
              <View class="min-w-0 flex-1">
                <CommandButton action={action()} commands={props.commands} row={row()}
                  placement={action().variant || action().kind === "link" ? undefined : "row"} />
              </View>
              <If when={accessory()}>
                {item => <CommandButton action={item()} commands={props.commands} />}
              </If>
            </View>
          }>
            <View class={`min-h-14 min-w-0 gap-3.5 px-3.5 py-2 ${props.commands.density === "touch" ? "items-start" : "flex-row items-center"}`}>
              <View class={`min-w-0 gap-0.5 ${props.commands.density === "touch" ? "w-full" : "flex-1"}`}>
                <If when={row().label}><KitText>{row().label}</KitText></If>
                <If when={row().value}><KitText variant="hint" class={toneClass(row().tone)}>{row().value}</KitText></If>
                <If when={row().description}><KitText variant="hint" class={row().tone ? toneClass(row().tone) : secondaryInk()}>{row().description}</KitText></If>
              </View>
              <CommandButton action={action()} commands={props.commands} appearance={action().variant ?? "slim"} />
            </View>
          </If>
        }>
          <If when={row().presentation === "expand"} else={
            <ActionTarget action={action()} focus={props.commands.focus()} focusAllowed={props.commands.focusAllowed()}
              onFocusIn={() => props.commands.focused(action().id)}
              onPress={() => props.commands.invoke(action().id)}
              class="min-h-14 min-w-0 flex-row items-center gap-3.5 overflow-hidden px-3.5 py-2"
              style={{ minHeight: row().minHeight }}
            >
              <View class="min-w-0 flex-1 gap-0.5">
                <KitText class={textInk()}>{row().label ?? action().label}</KitText>
                <If when={row().description}><KitText variant="hint" class={secondaryInk()}>{row().description}</KitText></If>
              </View>
              <If when={row().cap} else={
                <KitText variant="hint" class={enabled() ? toneClass(row().tone ?? "success") : "text-faint"}>{row().value ?? action().label}</KitText>
              }>
                <KeyCap>{row().cap}</KeyCap>
              </If>
            </ActionTarget>
          }>
            <CommandButton action={action()} commands={props.commands} row={row()} placement="row"
              disclosure={row().selected ? "expanded" : "collapsed"} />
          </If>
        </If>
      }>
        <StatusLine row={row()} commands={props.commands} />
      </If>
    }>
      <Banner tone={row().tone}
        action={<CommandButton action={action()} commands={props.commands} appearance={action().variant ?? "text"} />}
      >{row().label ?? row().description}</Banner>
    </If>
  );
}

function RowView(props: { row: Row; commands: Commands; drafts: Drafts; submit?: Action }) {
  const row = () => props.row;
  // The row key includes its kind. Its shape stays stable while its data updates.
  switch (row().kind) {
    case "text":
      return <TextLine row={props.row as TextRow} commands={props.commands} />;
    case "action":
      return <MiscActionRow row={props.row as ActionRow} commands={props.commands} />;
    case "secret": {
      const current = () => props.row as Extract<Row, { kind: "secret" }>;
      return (
        <If when={current().action} else={<KitText variant="hint" class="text-muted-foreground">{current().label}</KitText>}>
          {action => <CommandButton action={action()} commands={props.commands} placement="row" row={{ id: current().id, label: current().label, description: current().description, action: action(), kind: "action" }} />}
        </If>
      );
    }
    case "input":
      return <InputRowView row={props.row as InputRow} commands={props.commands} drafts={props.drafts} submit={props.submit} />;
    case "toggle": {
      const current = () => props.row as Extract<Row, { kind: "toggle" }>;
      const ink = () => current().action.enabled === false;
      return (
        <View class={current().indented ? "ml-3.5 border-l-2 border-border" : ""} onFocusIn={() => props.commands.focused(current().action.id)}>
          <Toggle
            id={current().id}
            label={current().label}
            description={current().description}
            checked={current().value}
            prominent={current().prominent}
            disabled={ink()}
            action={current().action}
            focus={props.commands.focus()}
            focusAllowed={props.commands.focusAllowed()}
            density={props.commands.density}
            onChange={(value) => props.commands.invoke(current().action.id, value)}
          >
            <View class="min-w-0 gap-0.5">
              <KitText class={ink() ? "text-faint" : ""} style={current().prominent ? { fontWeight: 600 } : undefined}>{current().label}</KitText>
              <If when={current().description}><KitText variant="hint" class={ink() ? "text-faint" : "text-muted-foreground"}>{current().description}</KitText></If>
            </View>
          </Toggle>
        </View>
      );
    }
    case "choices":
      return <ChoiceRow row={props.row as Extract<Row, { kind: "choices" }>} commands={props.commands} />;
    case "progress": {
      const current = () => props.row as Extract<Row, { kind: "progress" }>;
      return (
        <View class="gap-2 py-1">
          <If when={current().valueLabel}><KitText variant="figure">{current().valueLabel}</KitText></If>
          <If when={current().label}><KitText>{current().label}</KitText></If>
          <ProgressTrack id={current().id} label={current().label ?? current().description} value={current().value} />
          <If when={current().description}><KitText variant="hint" class="text-muted-foreground">{current().description}</KitText></If>
        </View>
      );
    }
  }
}

function ChoiceRow(props: { row: Extract<Row, { kind: "choices" }>; commands: Commands }) {
  const row = () => props.row;
  const presentation = (): ChoicePresentation => row().presentation ?? "options";
  const slim = () => presentation() === "slim";
  const target = () => row().options.find(option => option.enabled !== false && option.id === row().value)
    ?? row().options.find(option => option.enabled !== false);
  return (
    <View class={slim() ? "min-h-14 min-w-0 flex-row items-center gap-3.5 px-3.5" : ""} onFocusIn={() => props.commands.focused(row().action.id)}>
      <If when={row().label || row().description}>
        <View class={slim() ? "min-w-0 flex-1 gap-0.5" : "min-w-0 gap-0.5 px-3.5"}>
          <If when={row().label}><KitText>{row().label}</KitText></If>
          <If when={row().description}><KitText variant="hint" class="text-muted-foreground">{row().description}</KitText></If>
        </View>
      </If>
      <ChoiceGroup label={row().label ?? row().action.label} presentation={presentation()}>
        <Each of={row().options} key={option => option.id}>
          {option => {
            const disabled = () => row().action.enabled === false || option().enabled === false;
            return (
              <Choice
                id={`${row().id}:${option().id}`}
                label={option().label}
                description={option().description}
                checked={option().id === row().value}
                disabled={disabled()}
                action={option().id === target()?.id ? row().action : undefined}
                focus={props.commands.focus()}
                focusAllowed={props.commands.focusAllowed()}
                density={props.commands.density}
                presentation={presentation()}
                onSelect={() => props.commands.invoke(row().action.id, option().id)}
              >
                <View class="min-w-0 flex-1 gap-0.5">
                  <KitText class={disabled() ? "text-faint" : "text-foreground"}>{option().label}</KitText>
                  <If when={option().description}><KitText variant="hint" testID={`option-description:${row().id}:${option().id}`} class={disabled() ? "text-faint" : "text-muted-foreground"}>{option().description}</KitText></If>
                </View>
              </Choice>
            );
          }}
        </Each>
      </ChoiceGroup>
    </View>
  );
}
