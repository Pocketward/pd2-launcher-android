import { pixelRatio, platform, signal, View } from "nsh";
import type { JSX } from "nsh";
import type { Action, Row, Tone } from "../contract";
import type { Commands } from "../rows";
import { ProgressTrack } from "../ui/controls";
import { PeopleIcon, LauncherWordmark } from "../ui/icons";
import { FocusBorder, KitText, useSpToDp } from "../ui/kit";
import { PlayBackground } from "../ui/play-background";
import { PlayButton } from "../ui/play-controls";
import { WindowHeader } from "../ui/window-header";
import type { SurfaceProps } from "./types";

const buttonGap = 10;
const playWithoutHeight = 48;

/** The original stage places each measured slot by integer division in device pixels. */
export function stageCenterOffset(room: number, extent: number, density: number, extra = 0) {
  const spare = Math.round(room * density) - Math.round(extent * density) + Math.round(extra * density);
  return Math.trunc(spare / 2) / density;
}

export function playStageTop(height: number, above: number, middle: number, below: number, extra = 0, density = 1) {
  const centered = stageCenterOffset(height, middle, density, extra);
  return Math.max(above, Math.min(centered, height - middle - below));
}

function StageSlot(props: {
  id: string;
  width: number;
  density: number;
  top: number;
  maxHeight?: number;
  onHeight: (height: number) => void;
  children: JSX.Element;
}) {
  const width = signal(0);
  return (
    <View
      testID={`play:${props.id}`}
      class="absolute w-fit max-w-full"
      style={{
        start: stageCenterOffset(props.width, width(), props.density),
        top: props.top,
        maxHeight: props.maxHeight,
        overflow: props.maxHeight === undefined ? "visible" : "hidden",
      }}
      onLayout={({ bounds }) => {
        width.set(bounds.size.width);
        props.onHeight(bounds.size.height);
      }}
    >
      {props.children}
    </View>
  );
}

/** Three measured slots keep the two launch buttons centered while their surrounding copy fits. */
function Stage(props: {
  above: (room: () => number | undefined) => JSX.Element;
  middle: JSX.Element;
  below: JSX.Element;
  extra: number;
  density: number;
}) {
  const size = signal({ width: 0, height: 0 });
  const above = signal(0);
  const middle = signal(0);
  const below = signal(0);
  const room = () => Math.max(0, size().height - middle());
  const roomAbove = () => size().height > 0 ? Math.max(0, room() - below()) : undefined;
  const top = () => playStageTop(size().height, above(), middle(), below(), props.extra, props.density);
  return (
    <View testID="play:stage" class="relative min-h-0 w-full grow overflow-hidden" onLayout={({ bounds }) => size.set(bounds.size)}>
      <StageSlot id="above" width={size().width} density={props.density} top={top() - above()} maxHeight={roomAbove()} onHeight={above.set}>
        {props.above(roomAbove)}
      </StageSlot>
      <StageSlot id="middle" width={size().width} density={props.density} top={top()} onHeight={middle.set}>
        {props.middle}
      </StageSlot>
      <StageSlot id="below" width={size().width} density={props.density} top={top() + middle()}
        maxHeight={size().height > 0 ? room() : undefined} onHeight={below.set}>
        {props.below}
      </StageSlot>
    </View>
  );
}

function Header(props: { brand: string; driver?: string; phone: boolean }) {
  return (
    <View class="w-full shrink-0">
      <WindowHeader class="min-h-12 w-full flex-row items-center justify-between">
        <LauncherWordmark label={props.brand} class="flex-1" />
        <If when={!props.phone && props.driver}>
          <KitText
            variant="hint"
            lines={1}
            testID="play:driver-label"
            class="shrink-0 text-muted-foreground"
            style={{ paddingStart: 12, textAlign: "end" }}
          >{props.driver}</KitText>
        </If>
      </WindowHeader>
      <If when={props.phone && props.driver}>
        <KitText
          variant="hint"
          lines={1}
          testID="play:driver-label"
          class="self-end text-muted-foreground"
          style={{ textAlign: "end" }}
        >{props.driver}</KitText>
      </If>
    </View>
  );
}

type ProgressRow = Extract<Row, { kind: "progress" }>;
type PlayStats = NonNullable<NonNullable<SurfaceProps["screen"]["play"]>["stats"]>;

function UpdateFigure(props: { row: ProgressRow; title: string }) {
  return (
    <View class="w-full">
      <View class="min-h-11 w-full flex-row items-baseline gap-3">
        <KitText variant="figure" lines={1} class="grow">{props.row.valueLabel ?? ""}</KitText>
        <KitText variant="hint" lines={1} class="shrink text-muted-foreground">{props.title}</KitText>
      </View>
      <View class="mt-2.5 w-full">
        <ProgressTrack id={props.row.id} value={props.row.value} label={props.title} />
      </View>
      <If when={props.row.description}>
        <KitText variant="hint" lines={2} class="text-muted-foreground" style={{ marginTop: 8 }}>{props.row.description}</KitText>
      </If>
    </View>
  );
}

function Above(props: { surface: SurfaceProps; phone: boolean; room?: number }) {
  const rows = () => props.surface.screen.sections.find(section => section.id === "update")?.rows ?? [];
  const progress = () => props.surface.screen.play?.state === "working"
    ? rows().find((row): row is ProgressRow => row.kind === "progress")
    : undefined;
  const failure = () => props.surface.screen.play?.state === "failed"
    ? rows().find(row => row.kind === "text" && row.id === "update-failure")
    : undefined;
  const logs = () => rows().find(row => row.kind === "action" && row.id === "logs");
  const failureHeight = signal(56);
  const linkHeight = () => props.room === undefined ? undefined : Math.min(48, Math.max(0, props.room - failureHeight() - 4));
  return (
    <View class={`max-w-full items-center pb-4 ${progress() || failure() ? (props.phone ? "w-[280px]" : "w-[400px]") : ""}`}>
      <If when={progress()}>
        {row => <UpdateFigure row={row()} title={props.surface.screen.title} />}
      </If>
      <If when={failure()}>
        {row => (
          <View class="w-full items-center">
            <View
              role="alert"
              focusable={props.surface.commands.focusAllowed()}
              onLayout={({ bounds }) => failureHeight.set(bounds.size.height)}
              class="group/launcher-focus relative min-h-14 w-full justify-center overflow-hidden rounded-(--radius-panel) bg-raised py-2 pl-3.5 pr-1.5"
            >
              <View class="absolute inset-y-0 left-0 w-[3px] bg-destructive" />
              <KitText variant="hint">{row().label}</KitText>
              <If when={platform.desktop && row().description}>
                <KitText variant="hint" class="text-muted-foreground">{row().description}</KitText>
              </If>
              <FocusBorder />
            </View>
            <If when={logs()}>
              {entry => <View class="mt-1 items-center"><Notice row={entry()} commands={props.surface.commands} linkHeight={linkHeight()} /></View>}
            </If>
          </View>
        )}
      </If>
      <If when={props.surface.screen.play?.state === "idle"}>
        <KitText variant="title" role="header" class="text-center text-muted-foreground" style={{ fontSize: 15 }}>
          {props.surface.screen.title}
        </KitText>
      </If>
    </View>
  );
}

function noticeInk(tone: Tone | undefined) {
  if (tone === "warning") return "text-warning";
  if (tone === "error") return "text-destructive";
  if (tone === "success") return "text-primary";
  return "text-muted-foreground";
}

function Notice(props: { row: Row; commands: Commands; linkHeight?: number }) {
  const text = () => props.row.kind === "text" || props.row.kind === "action" ? props.row.label : undefined;
  const tone = () => props.row.kind === "text" || props.row.kind === "action" ? props.row.tone : undefined;
  const action = () => props.row.kind === "action" ? props.row.action : undefined;
  const spacing = () => {
    switch (props.row.id) {
      case "program-warning": return "mt-2.5";
      case "driver-failure": return "pb-1.5";
      case "game-language": return "w-full pb-1";
      case "start-after-update": return "mt-1";
      default: return "";
    }
  };
  return (
    <View class={`max-w-full items-center ${spacing()}`} testID={`play:notice:${props.row.id}`}>
      <If when={text()}>
        <KitText variant="hint" class={`text-center ${noticeInk(tone())}`}>{text()}</KitText>
      </If>
      <If when={action()}>
        {entry => (
          <View class={props.row.id === "play-problem" ? "pt-1" : ""}>
            <PlayButton action={entry()} commands={props.commands} variant="link" minHeight={props.linkHeight} />
          </View>
        )}
      </If>
      <If when={props.row.description}>
        <KitText variant="hint" class={`text-center ${noticeInk(tone())}`}>{props.row.description}</KitText>
      </If>
    </View>
  );
}

function Below(props: { surface: SurfaceProps; phone: boolean }) {
  const details = () => props.surface.screen.sections.find(section => section.id === "details")?.rows ?? [];
  const driver = () => details().filter(row => row.id === "driver" || row.id === "driver-failure" || row.id === "driver-settings");
  const program = () => details().find(row => row.id === "program-warning");
  const facts = () => details().filter(row => !row.id.startsWith("driver") && row.id !== "program-warning");
  return (
    <View class="max-w-full items-center">
      <If when={program()}>
        {row => (
          <View class={`max-w-full items-center ${props.phone ? "w-[320px]" : "w-[340px]"}`}>
            <Notice row={row()} commands={props.surface.commands} />
          </View>
        )}
      </If>
      <If when={driver().length > 0}>
        <View class={`max-w-full items-center pt-3 ${props.phone ? "w-[280px]" : "w-[300px]"}`}>
          <Each of={driver()} key={row => row.id}>
            {row => <Notice row={row()} commands={props.surface.commands} />}
          </Each>
        </View>
      </If>
      <View class="h-2.5 shrink-0" />
      <Each of={facts()} key={row => row.id}>
        {row => (
          <View class={row().id === "game-language" ? props.phone ? "max-w-full w-[320px]" : "max-w-full w-[340px]" : "max-w-full"}>
            <Notice row={row()} commands={props.surface.commands} />
          </View>
        )}
      </Each>
    </View>
  );
}

function Stats(props: { stats?: PlayStats }) {
  const spToDp = useSpToDp();
  const dotClass = () => {
    switch (props.stats?.realm) {
      case "online": return "bg-primary";
      case "slow": return "bg-warning";
      case "down": return "bg-destructive";
      default: return "border border-faint";
    }
  };
  return (
    <View testID="play:stats" class="max-w-full shrink-0 items-center justify-end pb-3">
      <If when={props.stats} else={
        <View class="min-h-2.5 opacity-0" importantForAccessibility="no-hide-descendants">
          <KitText variant="hint" lines={1}>{"\u00a0"}</KitText>
        </View>
      }>
        {stats => (
          <View testID="play:stats-label" accessible accessibilityLabel={stats().accessibilityLabel} class="max-w-full">
            <View importantForAccessibility="no-hide-descendants" class="max-w-full flex-row items-center gap-1.5">
              <View class="h-2.5 w-2.5 shrink-0 items-center justify-center">
                <View class={`h-2 w-2 rounded-full ${dotClass()}`} />
              </View>
              <KitText variant="hint" lines={1} class="shrink">{stats().label}</KitText>
              <If when={stats().count !== undefined}>
                <View class="mx-2 h-3.5 w-px shrink-0 bg-border" />
                <PeopleIcon size={spToDp(16)} />
                <KitText
                  variant="hint"
                  lines={1}
                  class="shrink-0"
                  style={{ fontWeight: 600, fontVariant: ["tabular-nums"] }}
                >
                  {stats().count}
                </KitText>
                <KitText variant="hint" lines={1} class="shrink text-muted-foreground">{stats().countLabel}</KitText>
              </If>
            </View>
          </View>
        )}
      </If>
    </View>
  );
}

function buttonVariant(action: Action) {
  if (action.id === "official-launcher") return "companion";
  if (action.id === "play-without-updating") return "without-update";
  return "hero";
}

export function PlaySurface(props: SurfaceProps) {
  const phone = () => props.screen.viewport?.phone ?? false;
  const insets = () => props.screen.viewport?.insets;
  const extra = () => props.screen.actions.some(action => action.id === "play-without-updating") ? playWithoutHeight + buttonGap : 0;
  return (
    <View class="relative min-h-0 flex-1 overflow-hidden bg-background">
      <PlayBackground />
      <View
        class="min-h-0 flex-1 items-center"
        style={{
          paddingTop: insets()?.top ?? 0,
          paddingRight: 20 + (insets()?.right ?? 0),
          paddingBottom: insets()?.bottom ?? 0,
          paddingLeft: 20 + (insets()?.left ?? 0),
        }}
      >
        <Header brand={props.screen.brand ?? "Project Diablo 2"} driver={props.screen.subtitle} phone={phone()} />
        <Stage
          extra={extra()}
          density={props.screen.viewport?.density ?? pixelRatio()}
          above={room => <Above surface={props} phone={phone()} room={room()} />}
          middle={
            <View class="max-w-full items-center gap-2.5">
              <Each of={props.screen.actions} key={action => action.id}>
                {action => (
                  <PlayButton
                    action={action()}
                    commands={props.commands}
                    variant={buttonVariant(action())}
                    phone={phone()}
                  />
                )}
              </Each>
            </View>
          }
          below={<Below surface={props} phone={phone()} />}
        />
        <Stats stats={props.screen.play?.stats} />
        <View class="h-px w-full max-w-[460px] shrink-0 bg-border" />
        <View testID="play:footer" class="w-full max-w-[460px] shrink-0 flex-row gap-1 py-1.5">
          <Each of={props.screen.headerActions ?? []} key={action => action.id}>
            {action => (
              <PlayButton
                action={action()}
                commands={props.commands}
                variant="foot"
                badge={action().id === "version" ? props.screen.play?.versionBadge : undefined}
              />
            )}
          </Each>
        </View>
      </View>
    </View>
  );
}
