import { effect, nativeComponent, pixelRatio, platform, Scroll, signal, token, View, windowSize } from "nsh";
import type { JSX, ViewRef } from "nsh";
import { Button, Dialog } from "nsh/base";
import type { Action, FlowFigure, InstallPreview, Screen, Step } from "../contract";
import { Rows } from "../rows";
import { ActionButton, ProgressTrack } from "../ui/controls";
import { LauncherWordmark } from "../ui/icons";
import { FocusBorder, FocusWash, KitText, StatusMark } from "../ui/kit";
import { launcherRipple } from "../ui/motion";
import { WindowHeader } from "../ui/window-header";
import type { SurfaceProps } from "./types";

type MarkTone = "done" | "waiting" | "working" | "error" | "warning" | "pending";

export function FlowStatusMark(props: { tone: MarkTone; label?: string }) {
  return <StatusMark state={props.tone === "done" ? "ok" : props.tone} label={props.label} dim />;
}

export function FlowRule(props: { vertical?: boolean; width?: number }) {
  return (
    <View
      class={`shrink-0 bg-border ${props.vertical ? "my-4 self-stretch" : "h-px w-full"}`}
      style={{ width: props.vertical ? props.width ?? 1 : undefined }}
      importantForAccessibility="no"
    />
  );
}

function railTone(step: Step, screen: Screen): MarkTone {
  if (step.state === "done") return "done";
  if (step.state === "pending") return "pending";
  return screen.flow?.stepTone === "failed" ? "error" : screen.flow?.stepTone ?? "waiting";
}

function StepRail(props: { screen: Screen; phone: boolean }) {
  const spoken = () => props.screen.flow?.stepLabel;
  return (
    <View class="shrink-0 flex-row items-center" accessible={!!spoken()} accessibilityLabel={spoken()} testID="flow:steps">
      <Each of={props.screen.steps ?? []} key={step => step.id}>
        {(step, index) => (
          <View class="shrink-0 flex-row items-center">
            <If when={index() > 0}>
              <View class={`mx-2 h-px ${props.phone ? "w-3" : "w-4"} ${step().state === "pending" ? "bg-border" : "bg-primary opacity-50"}`} />
            </If>
            <View class="h-5 w-5 shrink-0 items-center justify-center">
              <FlowStatusMark tone={railTone(step(), props.screen)} />
            </View>
            <If when={!props.phone || step().state === "current"}>
              <KitText variant="hint" lines={1} class={`ml-1.5 ${step().state === "current" ? "" : step().state === "done" ? "text-muted-foreground" : "text-faint"}`}>{step().label}</KitText>
            </If>
            <If when={step().state === "current" && props.screen.flow?.progressLabel}>
              <KitText variant="hint" lines={1} class="ml-1.5 text-muted-foreground">{"· "}{props.screen.flow?.progressLabel}</KitText>
            </If>
          </View>
        )}
      </Each>
    </View>
  );
}

function FlowHeader(props: { screen: Screen; phone: boolean }) {
  return (
    <View class="shrink-0" testID="flow:header">
      <WindowHeader class={props.phone ? "px-5" : "min-h-14 flex-row items-center gap-4 px-5"}>
        <LauncherWordmark label={props.screen.brand ?? "Project Diablo 2"} class={props.phone ? undefined : "flex-1"} />
        <If when={!!props.screen.steps?.length}>
          <View class={props.phone ? "pb-3" : "shrink-0"}>
            <StepRail screen={props.screen} phone={props.phone} />
          </View>
        </If>
      </WindowHeader>
      <If when={props.screen.flow?.progress !== undefined} else={<FlowRule />}>
        <View class="h-0.5 shrink-0 bg-border">
          <View class="h-full bg-primary" style={{ width: `${100 * (props.screen.flow?.progress ?? 0)}%` }} />
        </View>
      </If>
    </View>
  );
}

const InstallerPicture = nativeComponent<{ enlarged?: boolean }>("pd2-installer-picture", { props: ["enlarged"] });

function InstallerPreview(props: { preview: InstallPreview; covered: boolean }) {
  const enlarged = signal(false);
  const close = () => enlarged.set(false);
  let trigger: ViewRef | undefined;
  let dismiss: ViewRef | undefined;
  effect(() => { if (props.covered) close(); });
  return (
    <>
      <Button
        ref={node => { trigger = node; }}
        class="group/launcher-focus group/launcher-indication h-[99px] w-[132px] shrink-0 overflow-hidden rounded-md bg-preview-background"
        accessibilityLabel={props.preview.title}
        accessibilityHint={props.preview.enlarge}
        testID="install:preview"
        focusable={!props.covered}
        android={launcherRipple()}
        onPress={() => enlarged.set(true)}
      >
        <InstallerPicture class="absolute inset-0 pointer-events-none" importantForAccessibility="no" />
        <View
          class="pointer-events-none absolute inset-x-0 bottom-0 px-1.5 pb-1 pt-3"
          style={{ backgroundImage: `linear-gradient(to bottom, transparent, ${token("preview-fade")})` }}
          importantForAccessibility="no-hide-descendants"
        >
          <KitText variant="label" lines={1} style={{ textTransform: "uppercase" }}>{props.preview.enlarge}</KitText>
        </View>
        <FocusWash shape="preview" />
        <FocusBorder class="rounded-md border border-border" />
      </Button>
      <Dialog
        open={enlarged() && !props.covered}
        animation="none"
        accessibilityLabel={props.preview.title}
        onOpen={() => dismiss?.focus()}
        onClose={() => { if (!props.covered) trigger?.focus(); }}
        onOpenChange={event => { if (!event.open) close(); }}
        class="h-full w-full bg-preview-background"
        testID="install:preview-full"
      >
        <Button
          ref={node => { dismiss = node; }}
          class="group/launcher-indication min-h-0 flex-1 items-center justify-end p-2"
          accessibilityLabel={props.preview.close}
          android={launcherRipple()}
          onPress={close}
          testID="install:preview-close"
        >
          <InstallerPicture enlarged class="pointer-events-none absolute inset-2" importantForAccessibility="no" />
          <KitText variant="hint" class="p-2 text-muted-foreground">{props.preview.close}</KitText>
          <FocusWash shape="rectangle" />
        </Button>
      </Dialog>
    </>
  );
}

function Figure(props: { figure: FlowFigure; covered: boolean }) {
  return (
    <View class="w-full">
      <If when={props.figure.valueLabel}>
        <View class="mb-2.5 w-full flex-row items-end gap-3">
          <KitText variant="figure" class={`min-w-0 flex-1 ${props.figure.dim ? "text-muted-foreground" : ""}`}>{props.figure.valueLabel}</KitText>
          <If when={props.figure.preview}>
            {preview => <InstallerPreview preview={preview()} covered={props.covered} />}
          </If>
        </View>
      </If>
      <ProgressTrack
        id="flow-figure"
        value={props.figure.value ?? (props.figure.moving ? undefined : 0)}
        tone={props.figure.tone}
        label={props.figure.valueLabel}
      />
      <If when={props.figure.caption}>
        <KitText variant="hint" class="text-muted-foreground" style={{ marginTop: 8 }}>{props.figure.caption}</KitText>
      </If>
    </View>
  );
}

const cornerMetrics = {
  phone: { height: 52, margin: 16, narrow: 112, wide: 148 },
  handheld: { height: 48, margin: 12, narrow: 104, wide: 132 },
};
const wordsWeight = 0.44;

export function flowCornerLayout(phone: boolean, inset: number, density: number) {
  const { height, margin, narrow, wide } = phone ? cornerMetrics.phone : cornerMetrics.handheld;
  // Compose rounds each constraint and padding before placing the corner row.
  const round = (dp: number) => Math.round(dp * density) / density;
  return {
    height: round(height), margin: round(margin), narrow: round(narrow), wide: round(wide),
    inset: round(inset), gap: round(12), padding: round(24),
  };
}

function FlowCorner(props: Pick<SurfaceProps, "commands"> & { action: Action; back?: boolean; layout: ReturnType<typeof flowCornerLayout> }) {
  const minWidth = () => props.action.kind === "primary" || props.action.enabled === false ? props.layout.wide : props.layout.narrow;
  return (
    <View class="min-w-0 shrink" onFocusIn={() => props.commands.focused(props.action.id)}>
      <ActionButton
        action={props.action}
        density={props.commands.density}
        placement={props.back ? "back" : "corner"}
        cornerSize={{ height: props.layout.height, minWidth: minWidth() }}
        padding={props.layout.padding}
        busy={props.commands.pending() === props.action.id}
        focus={props.commands.focus()}
        focusAllowed={props.commands.focusAllowed()}
        onPress={() => props.commands.invoke(props.action.id)}
      />
    </View>
  );
}

function CornerGroup(props: Pick<SurfaceProps, "commands" | "screen"> & { actions: Action[]; layout: ReturnType<typeof flowCornerLayout> }) {
  return (
    <Each of={props.actions} key={action => action.id}>
      {action => <FlowCorner action={action()} commands={props.commands} layout={props.layout} back={action().id === props.screen.back?.id} />}
    </Each>
  );
}

function FlowPane(props: Pick<SurfaceProps, "commands" | "store" | "screen"> & {
  phone: boolean;
  pane: "words" | "body" | "stacked";
  width?: number;
  start?: Action[];
  end?: Action[];
  children?: JSX.Element;
}) {
  const start = () => props.start ?? [];
  const end = () => props.end ?? [];
  const metrics = () => props.phone ? cornerMetrics.phone : cornerMetrics.handheld;
  const horizontal = () => props.pane === "body" ? 16 : 20;
  const corners = () => flowCornerLayout(props.phone, horizontal(), props.screen.viewport?.density ?? pixelRatio());
  const top = () => props.pane === "body" ? 8 : props.phone ? 16 : 20;
  const pills = () => start().length + end().length > 0;
  // A one-column pane cannot fit four corners in a row: the start corners go above the end corners.
  const lines = () => props.pane === "stacked" && start().length + end().length > 2 ? 2 : 1;
  const barHeight = () => lines() * metrics().height + (lines() - 1) * corners().gap;
  const offsetKey = `screen:${props.screen.id}${props.pane === "words" ? ":words" : ""}`;
  const initialOffset = props.store.offsets.get(offsetKey);
  const fadeHeight = () => 28 + barHeight() + metrics().margin;
  const fade = () => `linear-gradient(to bottom, ${token("flow-fade-clear")} 0%, ${token("flow-fade-middle")} ${2800 / fadeHeight()}%, ${token("background")} ${100 * (28 + metrics().height / 2) / fadeHeight()}%)`;
  return (
    <View
      class="min-h-0 min-w-0"
      style={props.width === undefined ? { flexGrow: 1, flexBasis: 0 } : { width: props.width, flexShrink: 0 }}
    >
      <Scroll
        class="min-h-0 min-w-0 flex-1"
        nativeID={props.phone ? undefined : `pd2-flow-${props.pane}`}
        testID={props.pane === "words" ? `pane:${props.screen.id}:words` : `pane:${props.screen.id}`}
        scrollbar={false}
        onScroll={({ offset }) => { if (!props.screen.dialog) props.store.offsets.set(offsetKey, offset.y); }}
        contentOffset={initialOffset === undefined ? undefined : { y: initialOffset }}
        contentStyle={{
          paddingHorizontal: horizontal(),
          paddingTop: top(),
          paddingBottom: pills() ? barHeight() + metrics().margin + 20 : props.pane === "body" ? 8 : 16,
        }}
        keyboardShouldPersistTaps="handled"
      >
        {props.children}
      </Scroll>
      <If when={pills()}>
        <View
          class="pointer-events-none absolute inset-x-0 bottom-0"
          accessibilityElementsHidden
          style={{ height: fadeHeight(), backgroundImage: fade() }}
        />
        <View
          class={`absolute inset-x-0 bottom-0 ${lines() > 1 ? "" : "flex-row items-center"}`}
          style={{ paddingHorizontal: corners().inset, paddingBottom: corners().margin, columnGap: corners().gap, rowGap: corners().gap, pointerEvents: "box-none" }}
          testID="flow:corners"
        >
          <View class="min-w-0 shrink flex-row items-center" style={{ columnGap: corners().gap, pointerEvents: "box-none" }}>
            <CornerGroup actions={start()} commands={props.commands} screen={props.screen} layout={corners()} />
          </View>
          <View class={`min-w-0 flex-row items-center justify-end ${lines() > 1 ? "" : "flex-1"}`} style={{ columnGap: corners().gap, pointerEvents: "box-none" }}>
            <CornerGroup actions={end()} commands={props.commands} screen={props.screen} layout={corners()} />
          </View>
        </View>
      </If>
    </View>
  );
}

function FlowWords(props: { screen: Screen; phone: boolean; lead?: JSX.Element }) {
  return (
    <View>
      <KitText role="header" variant="title">{props.screen.title}</KitText>
      <If when={props.screen.subtitle}>
        <KitText variant="intro" class="text-muted-foreground" style={{ marginTop: 6 }}>{props.screen.subtitle}</KitText>
      </If>
      <If when={props.screen.flow?.figure || props.lead}>
        <View class={props.phone ? "mt-4" : "mt-5"}>
          <If when={props.screen.flow?.figure}>{figure => <Figure figure={figure()} covered={!!props.screen.dialog} />}</If>
          {props.lead}
        </View>
      </If>
    </View>
  );
}

function SectionBody(props: SurfaceProps) {
  return (
    <View class="gap-2">
      <Each of={props.screen.sections} key={section => section.id}>
        {section => (
          <View class="w-full">
            <If when={section().title}><KitText role="header" class="font-semibold">{section().title}</KitText></If>
            <If when={section().description}><KitText class="text-muted-foreground">{section().description}</KitText></If>
            <Rows rows={section().rows} commands={props.commands} drafts={props.drafts} />
          </View>
        )}
      </Each>
    </View>
  );
}

export function FlowScaffold(props: SurfaceProps & { lead?: JSX.Element; children?: JSX.Element }) {
  const stacked = () => platform.desktop ? windowSize().width < 600 : props.screen.viewport?.phone ?? true;
  const splitWidth = signal<number>();
  const ratio = () => props.screen.viewport?.density ?? pixelRatio();
  const divider = () => Math.round(ratio()) / ratio();
  const panes = () => {
    const width = splitWidth();
    if (width === undefined) return;
    // Compose lays out the divider and weights in whole physical pixels before it measures wrapping text.
    const space = Math.max(0, Math.round(width * ratio()) - Math.round(ratio()));
    const words = Math.round(space * wordsWeight);
    return { words: words / ratio(), body: (space - words) / ratio() };
  };
  const hideBars = () => props.screen.viewport?.hideFlowBars === true;
  const getAction = (id: string) => props.screen.actions.find(action => action.id === id)
    ?? (props.screen.back?.id === id ? props.screen.back : undefined);
  const corners = (ids: string[]) => ids.map(getAction).filter((action): action is Action => !!action);
  const start = (): Action[] => {
    const flow = props.screen.flow;
    if (hideBars()) return [];
    if (flow?.startActions) return corners(flow.startActions);
    if (flow?.startAction) return corners([flow.startAction]);
    return props.screen.back ? [props.screen.back] : [];
  };
  const end = (): Action[] => {
    const flow = props.screen.flow;
    if (hideBars()) return [];
    if (flow?.endActions) return corners(flow.endActions);
    if (flow?.endAction) return corners([flow.endAction]);
    const first = props.screen.actions.find(action => action.id !== start()[0]?.id);
    return first ? [first] : [];
  };
  const body = () => props.children ?? <SectionBody screen={props.screen} drafts={props.drafts} commands={props.commands} store={props.store} />;
  return (
    <View class="min-h-0 flex-1 bg-background">
      <If when={!hideBars()}><FlowHeader screen={props.screen} phone={stacked()} /></If>
      <If when={stacked()} else={
        <View class="min-h-0 flex-1 flex-row" onLayout={({ bounds }) => splitWidth.set(bounds.size.width)}>
          {/* The initial typesetting must use the snapped widths. Native Shell can retain the
              first text layout when a width change leaves the rounded box the same size. */}
          <If when={panes()}>
            {columns => (
              <>
                <FlowPane screen={props.screen} store={props.store} commands={props.commands} phone={false} pane="words" width={columns().words} start={start()}>
                  <FlowWords screen={props.screen} phone={false} lead={props.lead} />
                </FlowPane>
                <FlowRule vertical width={divider()} />
                <FlowPane screen={props.screen} store={props.store} commands={props.commands} phone={false} pane="body" width={columns().body} end={end()}>
                  {body()}
                </FlowPane>
              </>
            )}
          </If>
        </View>
      }>
        <FlowPane screen={props.screen} store={props.store} commands={props.commands} phone pane="stacked" start={start()} end={end()}>
          <FlowWords screen={props.screen} phone lead={props.lead} />
          <View class="mt-2">{body()}</View>
        </FlowPane>
      </If>
    </View>
  );
}
