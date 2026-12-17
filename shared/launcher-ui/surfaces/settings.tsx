import { cleanup, effect, keymap, platform, Scroll, signal, token, View, windowSize } from "nsh";
import type { JSX } from "nsh";
import type { Action, ActionRow, ChoicesRow, InlineConfirmation, Row, Screen, Section, TextRow, ToggleRow } from "../contract";
import { Rows } from "../rows";
import { GamepadStatus } from "../gamepad-status";
import type { Commands } from "../rows";
import { ActionButton, ActionTarget, Choice, ChoiceGroup, Toggle, toneClass } from "../ui/controls";
import { Icon } from "../ui/icons";
import { Banner, Dot, GroupLabel, KitText, Rule, StatusMark, readingFocus } from "../ui/kit";
import { WindowHeader } from "../ui/window-header";
import { AppUpdateSection } from "./about";
import type { SurfaceProps } from "./types";

type SettingsLayout = {
  commands: Commands;
  phone: boolean;
};

export function SettingsSurface(props: SurfaceProps) {
  const navigation = () => props.screen.navigation;
  const compactRail = () => platform.desktop && !!navigation() && windowSize().width < 620;
  const phone = () => props.screen.viewport?.phone ?? !navigation();
  const index = () => !navigation() && props.screen.id === "settings";
  const sections = () => props.screen.sections;
  const railFocused = signal(false);
  const detailCommands = useDetailEntry(props.commands, () => navigation()?.detailFocus, railFocused);
  return (
    <View class="min-h-0 w-full flex-1 flex-row">
      <If when={compactRail() ? undefined : navigation()}>{menu => (
        <>
          <View class="w-[240px] shrink-0" testID="settings.sidebar">
            <SettingsHeader title={menu().label ?? props.screen.title} back={props.screen.back} commands={props.commands} />
            <CategoryList
              rows={menu().rows} selected={menu().selected} phone={false}
              store={props.store} screen={props.screen} commands={props.commands}
              onFocusChange={railFocused.set}
            />
          </View>
          <Rule vertical inset={12} testID="settings.pane-rule" />
        </>
      )}</If>
      <View class="min-h-0 min-w-0 flex-1">
        <If when={compactRail()}>{() => (
          <>
            <SettingsHeader title={navigation()?.label ?? props.screen.title} back={props.screen.back} commands={props.commands} />
            <View class="shrink-0 flex-row flex-wrap gap-1 px-2 pb-1" testID="settings.compact-tabs" onFocusIn={() => railFocused.set(true)} onFocusOut={() => railFocused.set(false)}>
              <Each of={navigation()?.rows ?? []} key={row => row.id}>{row => (
                <SettingsTarget
                  action={row().action}
                  commands={props.commands}
                  role="tab"
                  wrapperClass="rounded-(--radius-panel)"
                  selected={navigation()?.selected === row().id}
                  class={`items-center justify-center rounded-(--radius-panel) px-2 ${navigation()?.selected === row().id ? "bg-selection" : ""}`}
                  minHeight={36}
                >
                  <KitText variant="hint" class={navigation()?.selected === row().id ? "text-primary" : ""}>{row().label ?? row().action.label}</KitText>
                </SettingsTarget>
              )}</Each>
            </View>
            <Rule />
          </>
        )}</If>
        <If when={!navigation()} else={<SettingsHeader title={props.screen.title} compact belowTitleBar={compactRail()} feedback={props.screen.feedback} commands={props.commands} />}>
          <SettingsHeader title={props.screen.title} back={props.screen.back} feedback={props.screen.feedback} commands={props.commands} />
          <Rule />
        </If>
        <If when={index()} else={<DetailPane screen={props.screen} store={props.store} commands={detailCommands} drafts={props.drafts} phone={phone()} />}>
          <CategoryList
            rows={sections().flatMap(section => section.rows.filter(isAction))}
            phone
            store={props.store}
            screen={props.screen}
            commands={props.commands}
          />
        </If>
      </View>
    </View>
  );
}

function useDetailEntry(commands: Commands, entry: () => string | undefined, railFocused: () => boolean): Commands {
  type Focus = NonNullable<ReturnType<Commands["focus"]>>;
  const local = signal<{ target: Focus; previous: Focus | undefined }>();
  // Host focus revisions are nonnegative. A repeated rail-to-page move must be a new request.
  let revision = -1;
  effect(() => {
    const id = entry();
    if (!id || !railFocused() || !commands.focusAllowed()) return;
    cleanup(keymap.bind("arrowright", () => {
      local.set({ target: { id, revision: revision-- }, previous: commands.focus() });
    }, { forFocus: true }));
  });
  return {
    ...commands,
    get density() { return commands.density; },
    focus() {
      const previous = commands.focus();
      const request = local();
      if (request && previous?.id === request.previous?.id && previous?.revision === request.previous?.revision) return request.target;
      return previous;
    },
  };
}

function SettingsHeader(props: {
  title: string;
  back?: Action;
  compact?: boolean;
  belowTitleBar?: boolean;
  feedback?: Screen["feedback"];
  commands: Commands;
}) {
  return (
    <WindowHeader class="min-h-14 shrink-0 flex-row items-center pl-2 pr-5" belowTitleBar={props.belowTitleBar}>
      <If when={props.back}>{back => (
        <SettingsButton action={back()} commands={props.commands} appearance="quiet" height={48} padding={14} label={back().label} />
      )}</If>
      <KitText
        variant={props.compact ? "pageTitle" : "title"} role="heading"
        class={`min-w-0 flex-1 ${props.back ? "pl-1" : "pl-3.5"}`}
      >{props.title}</KitText>
      <If when={props.feedback}>{status => (
        <View
          class="ml-2 flex-row items-center gap-2"
          role={status().tone === "error" || status().tone === "warning" ? "alert" : undefined}
          accessibilityLiveRegion={status().tone === "error" ? "assertive" : "polite"}
        >
          <Dot
            tone={status().tone === "error" ? "error" : status().tone === "warning" ? "warning" : undefined}
            class={status().tone === "success" ? "bg-faint" : undefined}
          />
          <KitText variant="hint" lines={1} class={status().tone === "error" ? "text-destructive" : "text-muted-foreground"}>
            {status().message}
          </KitText>
        </View>
      )}</If>
    </WindowHeader>
  );
}

function isAction(row: Row): row is ActionRow {
  return row.kind === "action";
}

function CategoryList(props: SettingsLayout & {
  rows: ActionRow[];
  selected?: string;
  store: SurfaceProps["store"];
  screen: Screen;
  onFocusChange?: (focused: boolean) => void;
}) {
  const key = "settings.categories";
  const offset = props.store.offsets.get(key);
  return (
    <Scroll
      testID="settings.categories"
      class="min-h-0 w-full flex-1"
      contentClass="px-2 py-1"
      role="navigation"
      scrollbar={false}
      onFocusIn={() => props.onFocusChange?.(true)}
      onFocusOut={() => props.onFocusChange?.(false)}
      contentOffset={offset === undefined ? undefined : { y: offset }}
      onScroll={({ offset: current }) => { if (!props.screen.dialog) props.store.offsets.set(key, current.y); }}
    >
      <Each of={props.rows} key={row => row.id}>{row => (
        <CategoryRow row={row()} selected={row().id === props.selected} phone={props.phone} commands={props.commands} />
      )}</Each>
    </Scroll>
  );
}

function CategoryRow(props: SettingsLayout & { row: ActionRow; selected: boolean }) {
  const row = () => props.row;
  const alert = () => row().tone === "warning" || row().tone === "error";
  return (
    <SettingsTarget
      action={row().action}
      commands={props.commands}
      hint={row().value}
      selected={props.selected}
      role={props.phone ? "button" : "tab"}
      class={`min-h-14 w-full flex-row items-center gap-3.5 py-1.5 pl-3.5 pr-3 ${props.selected ? "bg-selection focus-visible:bg-selection" : ""}`}
    >
      <If when={row().icon}>{icon => <Icon name={icon()} size={22} color={token(props.selected ? "primary" : "muted-foreground")} />}</If>
      <View class="min-w-0 flex-1 gap-px">
        <KitText class={props.selected ? "text-primary" : ""} style={props.selected ? { fontWeight: 600 } : undefined}>
          {row().label ?? row().action.label}
        </KitText>
        <If when={row().value}>{summary => (
          <View class="min-w-0 flex-row items-center gap-2">
            <If when={alert()} else={<If when={row().news}><Dot tone="warning" /></If>}>
              <StatusMark state={row().tone === "error" ? "error" : "warning"} />
            </If>
            <KitText variant="hint" lines={1} class={`min-w-0 shrink ${alert() ? toneClass(row().tone) : "text-muted-foreground"}`}>
              {summary()}
            </KitText>
          </View>
        )}</If>
      </View>
      <If when={props.phone}><Disclosure /></If>
    </SettingsTarget>
  );
}

function DetailPane(props: SurfaceProps & { phone: boolean }) {
  const key = `screen:${props.screen.id}`;
  const offset = props.store.offsets.get(key);
  return (
    <Scroll
      testID="settings.detail-pane"
      class="min-h-0 w-full flex-1"
      scrollbar={false}
      contentOffset={offset === undefined ? undefined : { y: offset }}
      onScroll={({ offset: current }) => { if (!props.screen.dialog) props.store.offsets.set(key, current.y); }}
    >
      <View class={`w-full px-2 pb-6 ${props.phone ? "max-w-[560px] self-center pt-3" : "max-w-[520px]"}`}>
        <Each of={props.screen.sections} key={section => section.id}>{(section, index) => (
          <SettingsSection
            section={section()}
            first={props.screen.sections.slice(0, index()).every(item => item.presentation === "notice")}
            phone={props.phone}
            commands={props.commands}
            drafts={props.drafts}
          />
        )}</Each>
      </View>
    </Scroll>
  );
}

function SettingsSection(props: SettingsLayout & { section: Section; first: boolean; drafts: SurfaceProps["drafts"] }) {
  const section = () => props.section;
  const app = () => section().presentation === "app-status" || section().presentation === "app-channel";
  const confirmation = () => section().inlineConfirmation;
  const rows = () => section().rows.filter(row => row.kind !== "action" || !confirmation()?.actions.includes(row.action.id));
  return (
    <View testID={`section:${section().id}`}>
      <If when={section().leadingRule || section().rowRules}><Rule inset={14} class={section().leadingRule ? "mt-5" : ""} /></If>
      <If when={section().title}>{title => <GroupLabel inset={14} top={props.first ? 8 : 24}>{title()}</GroupLabel>}</If>
      <If when={section().description}>{hint => <KitText variant="hint" class="px-3.5 pb-1 text-muted-foreground">{hint()}</KitText>}</If>
      <If when={app()} else={
        <Each of={rows()} key={row => `${row.kind}:${row.id}`}>{row => (
          <>
            <If when={section().rulesBefore?.includes(row().id)}><Rule inset={14} /></If>
            <SettingsRowView
              row={row()}
              notice={section().presentation === "notice"}
              phone={props.phone}
              commands={props.commands}
              drafts={props.drafts}
            />
            <If when={confirmation()?.afterRow === row().id ? confirmation() : undefined}>{inline => (
              <Confirmation section={section()} confirmation={inline()} commands={props.commands} />
            )}</If>
          </>
        )}</Each>
      }>
        <AppUpdateSection section={section()} commands={props.commands} />
      </If>
    </View>
  );
}

function SettingsRowView(props: SettingsLayout & { row: Row; notice: boolean; drafts: SurfaceProps["drafts"] }) {
  switch (props.row.kind) {
    case "action": return <SettingsAction row={props.row as ActionRow} phone={props.phone} commands={props.commands} />;
    case "text": return <SettingsText row={props.row as TextRow} notice={props.notice} />;
    case "toggle": return <ToggleSetting row={props.row as ToggleRow} commands={props.commands} />;
    case "choices": return <ChoiceSetting row={props.row as ChoicesRow} commands={props.commands} />;
    default: return <Rows rows={[props.row]} commands={props.commands} drafts={props.drafts} />;
  }
}

function SettingsAction(props: SettingsLayout & { row: ActionRow }) {
  const row = () => props.row;
  const narrow = () => props.phone && row().presentation !== "note-action";
  const labelledButton = () => row().presentation === "inline-action" || row().presentation === "note-action";
  const reveal = () => row().presentation === "inline" && !row().value;
  const faded = () => row().dim || row().action.enabled === false;
  return (
    <View testID={`row:${row().id}`} class="min-w-0">
      <If when={labelledButton()} else={
        <SettingsTarget
          action={row().action} commands={props.commands}
          label={row().label}
          expanded={row().expanded}
          hint={[reveal() && row().action.label, row().value, row().description, ...row().notes ?? []].filter(Boolean).join(". ") || undefined}
          class="w-full flex-row items-center gap-3.5 overflow-hidden px-3.5 py-2"
          minHeight={row().minHeight ?? (reveal() ? 48 : row().presentation === "inline" ? 56 : 60)}
        >
          <If when={row().presentation === "inline"} else={
            <>
              <SettingCopy row={row()} dim={faded()} />
              <Disclosure dim={faded()} expanded={row().expanded} />
            </>
          }>
            <KitText variant={reveal() ? "hint" : "body"} class={`min-w-0 flex-1 ${faded() ? "text-faint" : ""}`}>
              {row().label ?? row().action.label}
            </KitText>
            <KitText variant="hint" lines={1} class={faded() ? "text-faint" : "text-primary"}>{row().value ?? row().action.label}</KitText>
            <If when={!reveal()}><Disclosure dim={faded()} /></If>
          </If>
        </SettingsTarget>
      }>
        <View class="min-h-14 w-full flex-row items-center gap-3.5 px-3.5 py-2.5">
          <If when={row().status}><StatusMark state={settingsStatus(row().status)} label={row().statusLabel} /></If>
          <SettingCopy row={row()} status>
            <If when={narrow()}>
              <View class="flex-row pt-px">
                <SettingsButton action={row().action} commands={props.commands} appearance="slim" />
              </View>
            </If>
          </SettingCopy>
          <If when={!narrow()}><SettingsButton action={row().action} commands={props.commands} appearance="slim" /></If>
        </View>
      </If>
    </View>
  );
}

function settingsStatus(status: ActionRow["status"]) {
  switch (status) {
    case "working": return "working";
    case "failed":
    case "error": return "error";
    case "paused":
    case "warning": return "warning";
    case "pending": return "pending";
    case "waiting": return "waiting";
    default: return "ok";
  }
}

function SettingCopy(props: { row: ActionRow; dim?: boolean; status?: boolean; children?: JSX.Element }) {
  const row = () => props.row;
  const status = () => props.status && row().description && row().tone;
  const valueColor = () => props.dim ? "text-faint" : row().tone ? toneClass(row().tone) : "text-primary";
  const descriptionColor = () => {
    const tone = row().descriptionTone ?? (status() ? row().tone : undefined);
    if (props.dim || tone === "faint") return "text-faint";
    return tone && tone !== "success" ? toneClass(tone) : "text-muted-foreground";
  };
  return (
    <View class="min-w-0 flex-1 gap-0.5">
      <KitText variant={row().status ? "hint" : "body"} class={props.dim ? "text-faint" : row().status ? "text-muted-foreground" : undefined}>
        {row().label ?? row().action.label}
      </KitText>
      <If when={row().value}>{value => <KitText variant="hint" class={valueColor()} lines={1}>{value()}</KitText>}</If>
      <If when={row().description}>{description => (
        <View class="min-w-0 flex-row items-center gap-2">
          <If when={status()}>
            <StatusMark
              state={row().tone === "error" ? "error" : row().tone === "warning" ? "warning" : "ok"}
              label={row().statusLabel}
            />
          </If>
          <KitText variant="hint" class={`min-w-0 shrink ${descriptionColor()}`}>{description()}</KitText>
        </View>
      )}</If>
      <Each of={row().notes ?? []}>{note => <KitText variant="hint" class={props.dim ? "text-faint" : "text-warning"}>{note()}</KitText>}</Each>
      {props.children}
    </View>
  );
}

function SettingsText(props: { row: TextRow; notice: boolean }) {
  const row = () => props.row;
  const gamepad = GamepadStatus();
  const value = () => row().presentation === "gamepad-status" ? gamepad?.() ?? row().value : row().value;
  const color = () => row().tone ? toneClass(row().tone) : "text-muted-foreground";
  const noticeTone = () => row().tone === "warning" || row().tone === "error" ? row().tone : undefined;
  const layout = () => {
    if (row().label) return row().presentation === "label" ? "min-h-14 justify-center py-2.5" : "min-h-14 py-2.5";
    if (props.notice) return "py-3";
    if (row().presentation === "note") return "py-1.5";
    return row().id.startsWith("save_sync.help.") ? "pb-1" : "py-2";
  };
  return (
    <If when={props.notice ? noticeTone() : undefined} else={
      <View
        testID={`row:${row().id}`}
        class={`min-w-0 gap-0.5 px-3.5 ${layout()}`}
        accessibilityLiveRegion={row().presentation === "gamepad-status" ? "polite" : undefined}
      >
        <If when={row().label}>{label => <KitText>{label()}</KitText>}</If>
        <If when={value()}>{message => <KitText variant="hint" class={color()}>{message()}</KitText>}</If>
        <If when={row().description}>{description => (
          <KitText variant="hint" class={row().id === "renderer" ? "text-faint" : color()}>{description()}</KitText>
        )}</If>
      </View>
    }>{tone => (
      <View class="px-1.5 py-1">
        <Banner tone={tone()} testID={`row:${row().id}`}>{row().value ?? row().description}</Banner>
      </View>
    )}</If>
  );
}

function Disclosure(props: { dim?: boolean; expanded?: boolean }) {
  return (
    <View class="shrink-0" importantForAccessibility="no">
      <KitText
        variant="title" lines={1} class={props.dim ? "text-faint" : "text-primary"}
        style={props.expanded === undefined ? undefined : { transform: [{ rotate: props.expanded ? "-90deg" : "90deg" }] }}
      >›</KitText>
    </View>
  );
}

function ToggleSetting(props: { row: ToggleRow; commands: Commands }) {
  const row = () => props.row;
  const disabled = () => row().action.enabled === false;
  return (
    <View class={row().indented ? "ml-3.5 border-l-2 border-border" : ""} onFocusIn={() => props.commands.focused(row().action.id)}>
      <Toggle
        id={row().id} action={row().action} label={row().label} description={row().description} checked={row().value}
        density={props.commands.density} disabled={disabled()} prominent={row().prominent}
        focus={props.commands.focus()} focusAllowed={props.commands.focusAllowed()}
        onChange={checked => props.commands.invoke(row().action.id, checked)}
      >
        <View class="min-w-0 gap-0.5">
          <KitText class={disabled() ? "text-faint" : undefined} style={row().prominent ? { fontWeight: 600 } : undefined}>{row().label}</KitText>
          <If when={row().description}>{description => (
            <KitText variant="hint" class={disabled() ? "text-faint" : "text-muted-foreground"}>{description()}</KitText>
          )}</If>
        </View>
      </Toggle>
    </View>
  );
}

function ChoiceSetting(props: { row: ChoicesRow; commands: Commands }) {
  const row = () => props.row;
  const desktop = platform.desktop;
  const presentation = desktop ? "segmented" : "slim";
  return (
    <View testID={`row:${row().id}`} class="min-h-14 min-w-0 justify-center px-3.5 py-1">
      <View class={desktop ? "min-w-0 items-start gap-1" : "min-w-0 flex-row items-center gap-3"}>
        <KitText class={desktop ? "min-w-0" : "min-w-0 flex-1"}>{row().label}</KitText>
        <View class={desktop ? "max-w-full" : "shrink-0"} onFocusIn={() => props.commands.focused(row().action.id)}>
          <ChoiceGroup label={row().label} presentation={presentation} compact={desktop} class={desktop ? "flex-wrap" : undefined}>
            <Each of={row().options} key={option => option.id}>{option => (
              <Choice
                id={`${row().id}:${option().id}`} label={option().label} description={option().description}
                action={row().value === option().id ? row().action : undefined}
                checked={row().value === option().id} disabled={row().action.enabled === false || option().enabled === false}
                density={props.commands.density} presentation={presentation} compact={desktop}
                focus={props.commands.focus()} focusAllowed={props.commands.focusAllowed()}
                onSelect={() => props.commands.invoke(row().action.id, option().id)}
              />
            )}</Each>
          </ChoiceGroup>
        </View>
      </View>
      <If when={row().description}>{description => <KitText variant="hint" class="text-muted-foreground">{description()}</KitText>}</If>
    </View>
  );
}

function Confirmation(props: { section: Section; confirmation: InlineConfirmation; commands: Commands }) {
  const actions = () => props.confirmation.actions
    .map(id => props.section.rows.find(row => row.kind === "action" && row.action.id === id))
    .filter((row): row is ActionRow => row?.kind === "action");
  return (
    <View class="gap-2 px-3.5 py-1.5" testID="settings.inline-confirmation">
      <KitText>{props.confirmation.message}</KitText>
      <View class="flex-row flex-wrap gap-2">
        <Each of={actions()} key={row => row.action.id}>{row => (
          <SettingsButton
            action={row().action} commands={props.commands} height={48} padding={16}
            appearance={row().action.kind === "danger" ? "danger" : "quiet"}
          />
        )}</Each>
      </View>
    </View>
  );
}

function SettingsButton(props: {
  action: Action;
  commands: Commands;
  appearance: "quiet" | "slim" | "danger";
  height?: number;
  padding?: number;
  label?: string;
}) {
  return (
    <View class="max-w-full shrink-0" onFocusIn={() => props.commands.focused(props.action.id)}>
      <ActionButton
        action={props.action}
        label={props.label}
        density={props.commands.density}
        appearance={props.appearance}
        height={props.height} padding={props.padding}
        busy={props.commands.pending() === props.action.id}
        focus={props.commands.focus()} focusAllowed={props.commands.focusAllowed()}
        onPress={() => props.commands.invoke(props.action.id)}
      />
    </View>
  );
}

function SettingsTarget(props: {
  action: Action;
  commands: Commands;
  class: string;
  selected?: boolean;
  expanded?: boolean;
  minHeight?: number;
  role?: "button" | "tab";
  wrapperClass?: string;
  label?: string;
  hint?: string;
  children?: JSX.Element;
}) {
  return (
    <ActionTarget
      action={props.action}
      class={props.class} style={{ minHeight: props.minHeight }}
      focusClass={readingFocus} wrapperClass={props.wrapperClass ?? "w-full rounded-(--radius-panel)"}
      selected={props.selected} role={props.role}
      expanded={props.expanded}
      label={props.label} hint={props.hint}
      busy={props.commands.pending() === props.action.id}
      focus={props.commands.focus()} focusAllowed={props.commands.focusAllowed()}
      onFocusIn={() => props.commands.focused(props.action.id)}
      onPress={() => props.commands.invoke(props.action.id)}
    >{props.children}</ActionTarget>
  );
}
