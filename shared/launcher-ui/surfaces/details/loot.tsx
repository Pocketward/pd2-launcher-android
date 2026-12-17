import { effect, Scroll, signal, token, View } from "nsh";
import type { ScrollRef, ViewRef } from "nsh";
import type { Action, ActionRow, Row, Section } from "../../contract";
import type { Commands } from "../../rows";
import { CircularProgress } from "../../ui/circular-progress";
import { ChoiceMark, toneClass } from "../../ui/controls";
import { Icon } from "../../ui/icons";
import { Banner, GroupLabel, KitText, Rule, StatusMark } from "../../ui/kit";
import type { SurfaceProps } from "../types";
import { actionRow, DetailButton, DetailTarget, InUseTag, textRow, TextLink } from "./controls";

type LootProps = Pick<SurfaceProps, "screen" | "commands">;

function PaneNote(props: { row: Row }) {
  return (
    <View accessibilityLiveRegion="polite" class="px-3.5 pb-1.5 pt-0.5">
      <KitText variant="hint" class="text-warning">{props.row.label}</KitText>
    </View>
  );
}

function TitleWithTag(props: {
  label: string;
  tag?: string;
  tuned?: boolean;
  teal?: boolean;
  onTint?: boolean;
  focusTint?: boolean;
}) {
  return (
    <View class="min-w-0 flex-row items-center gap-2">
      <KitText lines={1} class={`min-w-0 shrink ${props.teal ? "text-primary" : ""}`} style={props.tuned ? { fontWeight: 600 } : undefined}>{props.label}</KitText>
      <If when={props.tag}>{tag => <InUseTag value={tag()} onTint={props.onTint} focusTint={props.focusTint} />}</If>
    </View>
  );
}

function PhoneTile(props: { row: ActionRow | Extract<Row, { kind: "text" }>; commands: Commands; prominent?: boolean; count?: boolean }) {
  const isAction = () => props.row.kind === "action" ? props.row.action : undefined;
  const label = () => props.row.label ?? isAction()?.label ?? "";
  const value = () => props.prominent ? props.row.value : props.count ? props.row.description : undefined;
  const body = () => props.count ? undefined : props.row.description;
  const external = () => isAction()?.kind === "link";
  const shape = () => props.prominent ? "min-h-[60px] py-2.5" : "min-h-14 py-1.5";
  const layout = () => `w-full flex-row items-center gap-3.5 pl-3.5 pr-3 ${shape()}`;
  const words = () => (
    <View class="min-w-0 flex-1 gap-px">
      <TitleWithTag label={label()} tuned={props.prominent} tag={props.prominent ? undefined : props.row.value} teal={props.row.id === "retry-authors"} />
      <If when={value()}><KitText variant="hint" class="text-primary" lines={1}>{value()}</KitText></If>
      <If when={body()}><KitText variant="hint" class="text-muted-foreground" lines={1}>{body()}</KitText></If>
    </View>
  );
  return (
    <View class={props.prominent ? "relative mb-1 mt-1.5 rounded-(--radius-panel) bg-card" : "w-full"}>
      <If when={isAction()} else={<View class={layout()}>{words()}</View>}>
        {action => (
          <DetailTarget action={action()} commands={props.commands} class={layout()} hint={props.row.description}>
            {words()}
            <If when={external()} else={<KitText variant="title" class="text-primary">›</KitText>}>
              <Icon name="external" size={18} color={token("primary")} />
            </If>
          </DetailTarget>
        )}
      </If>
      <If when={props.prominent}>
        <View class="pointer-events-none absolute inset-0 rounded-(--radius-panel) border border-border" importantForAccessibility="no" />
      </If>
    </View>
  );
}

function PhoneBrowse(props: LootProps) {
  return (
    <Scroll class="min-h-0 flex-1" contentClass="px-2 pb-[88px]" testID="pane:settings-loot-filters" scrollbar={false}>
      <Each of={props.screen.sections} key={section => section.id}>
        {section => (
          <View>
            <GroupLabel inset={14} top={section().id === "in-use" ? 12 : undefined}>{section().title}</GroupLabel>
            <Each of={section().rows} key={row => `${row.kind}:${row.id}`}>
              {(row, index) => (
                <View>
                  <If when={(section().id === "authors" || section().id === "help") && index() > 0 && row().id !== "retry-authors"}>
                    <Rule inset={14} />
                  </If>
                  <PhoneBrowseRow row={row()} commands={props.commands} count={section().id === "device"} />
                </View>
              )}
            </Each>
          </View>
        )}
      </Each>
    </Scroll>
  );
}

function PhoneBrowseRow(props: { row: Row; commands: Commands; count: boolean }) {
  const tile = () => props.row.kind === "action" || (props.row.kind === "text" && props.row.tone !== "warning") ? props.row : undefined;
  return (
    <>
      <If when={tile()}>
        {row => <PhoneTile row={row()} commands={props.commands} prominent={row().id === "in-use-filter"} count={props.count} />}
      </If>
      <If when={props.row.kind === "text" && props.row.tone === "warning"}><PaneNote row={props.row} /></If>
      <If when={props.row.kind === "progress"}><View class="items-center p-6"><CircularProgress size={24} strokeWidth={2} /></View></If>
    </>
  );
}

function AuthorList(props: LootProps) {
  const navigation = () => props.screen.navigation;
  const note = () => props.screen.sections.find(section => section.id === "author-status")?.rows[0];
  return (
    <Scroll
      class="h-full w-[240px] shrink-0"
      contentClass="p-2"
      role="navigation"
      accessibilityLabel={navigation()?.label}
      scrollbar={false}
    >
      <Each of={navigation()?.rows ?? []} key={row => row.id}>
        {row => {
          const shown = () => row().id === navigation()?.selected;
          return (
            <DetailTarget
              action={row().action}
              commands={props.commands}
              selected={shown()}
              class="group/details-marker w-full min-h-14 flex-row items-center gap-2 py-1.5 pl-3.5 pr-3"
            >
              <TitleWithTag label={row().action.label} tuned={shown()} teal={shown()} />
              <If when={row().description}>
                <KitText variant="hint" class="text-muted-foreground" lines={1}>{row().description}</KitText>
              </If>
              <If when={row().value}>{value => <InUseTag value={value()} onTint={shown()} focusTint />}</If>
            </DetailTarget>
          );
        }}
      </Each>
      <If when={note()}>{row => <PaneNote row={row()} />}</If>
    </Scroll>
  );
}

function FilterSlot(props: { row: ActionRow; commands: Commands; onWidth: (width: number) => void }) {
  const status = () => props.row.selected && !props.row.checked && props.row.value;
  return (
    <View
      class="absolute right-0 top-0 min-h-12 flex-row items-center"
      onLayout={({ bounds }) => props.onWidth(bounds.size.width)}
    >
      <If when={props.row.accessory}>
        {accessory => (
          <View class="min-h-12 flex-row items-center pr-3.5">
            <If when={status()}>
              <View accessibilityLiveRegion="polite">
                <KitText variant="hint" class="text-muted-foreground" lines={1}>{props.row.value}</KitText>
              </View>
            </If>
            <TextLink action={accessory()} commands={props.commands} />
          </View>
        )}
      </If>
      <If when={!props.row.accessory && status()}>
        <View class="min-h-12 flex-row items-center gap-2 pl-2.5 pr-6" accessibilityLiveRegion="polite">
          <If when={props.row.tone === "info"}><StatusMark state="working" /></If>
          <If when={props.row.tone === "error"}><StatusMark state="error" /></If>
          <KitText variant="hint" class={props.row.tone === "error" ? "" : props.row.tone === "success" ? "text-primary" : "text-muted-foreground"} lines={1}>{props.row.value}</KitText>
        </View>
      </If>
    </View>
  );
}

function FilterRow(props: { row: ActionRow; commands: Commands; clear: (row: ViewRef) => boolean }) {
  const slotWidth = signal(0);
  const container = signal<ViewRef>();
  const descriptionColor = () => props.row.descriptionTone === "faint" ? "text-faint"
    : props.row.descriptionTone ? toneClass(props.row.descriptionTone) : "text-muted-foreground";
  let cleared = false;
  effect(() => {
    const row = container();
    if (!props.row.selected) cleared = false;
    else if (!cleared && row) cleared = props.clear(row);
  });
  return (
    <View ref={container.set} class="relative w-full">
      <DetailTarget
        action={props.row.action}
        commands={props.commands}
        wrapperClass="w-full rounded-(--radius-panel)"
        class="group/details-marker w-full min-h-16 flex-row items-center gap-3.5 pl-3.5"
        checked={props.row.checked}
        selected={props.row.selected}
        hint={props.row.description}
      >
        <ChoiceMark checked={props.row.checked ?? false} clearer />
        <View class="min-w-0 flex-1 gap-0.5">
          <View class="min-h-6 justify-center" style={{ paddingRight: props.row.selected ? slotWidth() : 14 }}>
            <TitleWithTag
              label={props.row.action.label}
              tuned={props.row.selected}
              onTint={props.row.selected}
              focusTint
              tag={props.row.checked ? props.row.value : undefined}
            />
          </View>
          <KitText variant="hint" class={`pr-3.5 ${descriptionColor()}`} lines={1}>{props.row.description}</KitText>
        </View>
      </DetailTarget>
      <If when={props.row.selected}>
        <FilterSlot row={props.row} commands={props.commands} onWidth={slotWidth.set} />
      </If>
    </View>
  );
}

function PaneHeader(props: { section?: Section; commands: Commands; handheld: boolean }) {
  const action = () => props.section?.rows.find(actionRow)?.action;
  const note = () => props.section?.rows.filter(textRow).find(row => row.id === "filter-note");
  return (
    <View>
      <View class={`flex-row pb-1 pl-3.5 pr-1 ${props.handheld ? "items-start pt-3" : "items-center pt-1"}`}>
        <View class="min-w-0 flex-1 gap-px">
          <If when={props.handheld}>
            <KitText variant="pageTitle" role="heading">{props.section?.title}</KitText>
          </If>
          <KitText variant="hint" class="text-muted-foreground">{props.section?.description}</KitText>
        </View>
        <If when={action()}>
          {action => <TextLink action={action()} commands={props.commands} external={action().id === "author-page"} />}
        </If>
      </View>
      <If when={note()}>
        {row => row().tone === "error"
          ? <View class="mx-1.5 my-1"><Banner tone="error">{row().label}</Banner></View>
          : <PaneNote row={row()} />}
      </If>
    </View>
  );
}

function EmptyPane(props: {
  row: Row;
  action?: Action;
  commands: Commands;
  handheld: boolean;
  phantom: number;
}) {
  return (
    <View
      class="absolute inset-0 items-center justify-center px-6"
      style={{ paddingTop: props.handheld ? 72 : 48, paddingBottom: props.phantom, pointerEvents: "box-none" }}
      accessibilityLiveRegion="polite"
    >
      <View class="max-w-full items-center gap-2" style={{ pointerEvents: "box-none" }}>
        <If when={props.row.kind === "progress"} else={
          <Icon name={props.row.id === "listing-error" ? "filter-off" : "folder-open"} size={48} color={token("faint")} />
        }>
          <CircularProgress size={48} strokeWidth={3} />
        </If>
        <KitText class="text-center">{props.row.label}</KitText>
        <KitText variant="hint" class="w-full max-w-[280px] text-center text-muted-foreground">{props.row.description}</KitText>
        <If when={props.action}>
          {action => (
            <View class="pt-2">
              <DetailButton action={action()} commands={props.commands} placement="empty" />
            </View>
          )}
        </If>
      </View>
    </View>
  );
}

function FilterPane(props: LootProps & { handheld: boolean; phantom: number }) {
  const header = () => props.screen.sections.find(section => section.id.startsWith("author-overview:"));
  const rows = () => props.screen.sections.find(section => section.id.startsWith("filters:"))?.rows ?? [];
  const empty = () => rows().find(row => row.kind === "text" || row.kind === "progress");
  const emptyAction = () => empty()?.id === "listing-error" ? rows().find(actionRow)?.action
    : empty()?.id === "no-local-filters" ? header()?.rows.find(actionRow)?.action : undefined;
  const filters = () => empty() ? [] : rows().filter(actionRow);
  const scrollRef = signal<ScrollRef>();
  let scrollOffset = 0;
  let requestedScroll = 0;

  function clear(row: ViewRef) {
    const scroll = scrollRef();
    if (!scroll) return false;
    const request = ++requestedScroll;
    void Promise.all([row.measure(), scroll.measure()]).then(([item, viewport]) => {
      if (!item || !viewport || request !== requestedScroll) return;
      const bottom = viewport.pagePosition.y + viewport.bounds.size.height - props.phantom;
      const over = item.pagePosition.y + item.bounds.size.height - bottom;
      if (over > 0) scroll.scrollTo({ y: scrollOffset + over, animated: true });
    });
    return true;
  }

  return (
    <View class="min-h-0 min-w-0 flex-1">
      <Scroll
        ref={scrollRef.set}
        class="min-h-0 w-full flex-1"
        contentClass="px-2"
        contentStyle={{ paddingBottom: props.phantom }}
        scrollbar={false}
        testID={`pane:${props.screen.id}`}
        onScroll={({ offset }) => { scrollOffset = offset.y; }}
      >
        <If when={header()}>
          {section => <PaneHeader section={section()} commands={props.commands} handheld={props.handheld} />}
        </If>
        <View role="radiogroup">
          <Each of={filters()} key={row => row.id}>
            {(row, index) => (
              <View>
                <If when={index() > 0 && !row().selected && !filters()[index() - 1]?.selected}><Rule inset={14} /></If>
                <FilterRow row={row()} commands={props.commands} clear={clear} />
              </View>
            )}
          </Each>
        </View>
      </Scroll>
      <If when={empty()}>
        {row => <EmptyPane row={row()} action={emptyAction()} commands={props.commands} handheld={props.handheld} phantom={props.phantom} />}
      </If>
    </View>
  );
}

export function LootFilters(props: LootProps) {
  const handheld = () => !!props.screen.navigation;
  const browse = () => !handheld() && props.screen.id === "settings-loot-filters";
  const use = () => props.screen.actions[0];
  return (
    <View class="relative min-h-0 flex-1">
      <If when={browse()} else={
        <View class="min-h-0 flex-1 flex-row">
          <If when={handheld()}>
            <AuthorList screen={props.screen} commands={props.commands} />
            <Rule vertical inset={12} />
          </If>
          <FilterPane screen={props.screen} commands={props.commands} handheld={handheld()} phantom={handheld() ? 80 : 88} />
        </View>
      }>
        <PhoneBrowse screen={props.screen} commands={props.commands} />
      </If>
      <If when={use()}>
        {action => (
          <View class="absolute bottom-0 right-0 max-w-full">
            <DetailButton action={action()} commands={props.commands} placement="corner" phone={!handheld()} />
          </View>
        )}
      </If>
      <If when={props.screen.feedback}>
        {feedback => (
          <View class="pointer-events-none absolute bottom-5 left-5" accessibilityLiveRegion="polite">
            <KitText variant="hint" class="text-warning">{feedback().message}</KitText>
          </View>
        )}
      </If>
    </View>
  );
}
