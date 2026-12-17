import { Canvas, Scroll, token, View } from "nsh";
import type { JSX } from "nsh";
import type { Action, ActionRow, Row, Section, TextRow, UpdateChannel } from "../contract";
import type { Commands } from "../rows";
import { ActionButton, ActionTarget, ChoiceMark, PaintedBorder, ProgressTrack } from "../ui/controls";
import { Icon } from "../ui/icons";
import { Dot, FocusWash, GroupLabel, KitText, Rule, StatusMark } from "../ui/kit";
import { WindowHeader } from "../ui/window-header";
import type { SurfaceProps } from "./types";

export function AboutSurface(props: SurfaceProps) {
  const product = () => props.screen.sections.find(section => section.id === "about.product");
  const technology = () => props.screen.sections.find(section => section.id === "about.tech");
  return (
    <View class="min-h-0 flex-1 bg-background">
      <WindowHeader class="min-h-14 shrink-0 flex-row items-center gap-1 px-2" role="toolbar" testID="about:toolbar">
        <If when={props.screen.back}>{back => <Pill action={back()} commands={props.commands} aboutBack />}</If>
        <KitText variant="title" role="header">{props.screen.title}</KitText>
      </WindowHeader>
      <Rule />
      <Scroll scrollbar={false} class="min-h-0 flex-1" contentClass="items-center">
        <View class="w-full max-w-[640px] gap-2 px-5 py-4">
          <KitText variant="title" testID="about:product">{product()?.title}</KitText>
          <Each of={product()?.rows.filter(isText) ?? []} key={row => row.id}>
            {row => <AboutLine row={row()} />}
          </Each>
          <GroupLabel top={32}>{technology()?.title}</GroupLabel>
          <Each of={technology()?.rows.filter(isText) ?? []} key={row => row.id}>
            {row => <AboutLine row={row()} />}
          </Each>
        </View>
      </Scroll>
    </View>
  );
}

function isText(row: Row): row is TextRow { return row.kind === "text"; }

function AboutLine(props: { row: TextRow }) {
  const id = () => props.row.id;
  return (
    <KitText
      testID={`row:${id()}`}
      variant={props.row.description ? "hint" : "body"}
      class={id() === "about.version" || props.row.description ? "text-muted-foreground" : ""}
      style={{ paddingTop: id() === "about.summary" ? 8 : id() === "about.end" ? 16 : 0 }}
    >{props.row.value ?? props.row.description}</KitText>
  );
}

function Pill(props: { action: Action; commands: Commands; aboutBack?: boolean; focusable?: boolean }) {
  return (
    <View class="shrink-0" onFocusIn={() => props.commands.focused(props.action.id)}>
      <ActionButton
        action={props.action}
        density={props.commands.density}
        focus={props.commands.focus()}
        focusAllowed={props.commands.focusAllowed()}
        busy={props.commands.pending() === props.action.id}
        focusable={props.commands.focusAllowed() && props.focusable !== false}
        appearance={props.aboutBack ? "quiet" : "slim"}
        height={48}
        padding={props.aboutBack ? 14 : 0}
        onPress={() => props.commands.invoke(props.action.id)}
      />
    </View>
  );
}

export function AppUpdateSection(props: { section: Section; commands: Commands }) {
  const status = () => props.section.rows.find((row): row is ActionRow => row.kind === "action");
  const progress = () => props.section.rows.find((row): row is Extract<Row, { kind: "progress" }> => row.kind === "progress");
  return (
    <If when={props.section.presentation === "app-status"} else={<ChannelSection section={props.section} commands={props.commands} />}>
      <If when={status()}>{row => (
        <View class="min-w-0 gap-2 px-3.5" testID="app-update-status">
          <View class="min-w-0 flex-row items-center gap-3">
            <View class="min-w-0 flex-1 gap-0.5">
              <KitText variant="pageTitle">{row().label}</KitText>
              <KitText variant="hint" class={row().tone === "warning" ? "text-warning" : "text-muted-foreground"}>{row().description}</KitText>
              <If when={props.section.rows.find(isText)?.description}>{line => <KitText variant="hint" class="text-muted-foreground">{line()}</KitText>}</If>
            </View>
            <Pill action={row().action} commands={props.commands} focusable={row().action.enabled !== false} />
          </View>
          <If when={progress()}>{bar => <ProgressTrack id={bar().id} label={bar().label} value={bar().value} />}</If>
        </View>
      )}</If>
    </If>
  );
}

function ChannelSection(props: { section: Section; commands: Commands }) {
  const actions = () => props.section.rows.filter((row): row is ActionRow => row.kind === "action");
  const main = () => actions()[0];
  const update = () => props.section.updateChannel;
  const chip = () => actions().find(row => row.action.id === update()?.versionAction);
  const sign = () => actions().find(row => row.id.endsWith(".sign"));
  const command = () => actions().find(row => row.id.endsWith(".action"));
  const info = (suffix: string) => props.section.rows.find((row): row is TextRow => row.kind === "text" && row.id.endsWith(suffix));
  const progress = (suffix: string) => props.section.rows.find((row): row is Extract<Row, { kind: "progress" }> => row.kind === "progress" && row.id.endsWith(suffix));
  const multi = () => !!info(".work") || !!main()?.description;
  const workTone = () => update()?.workTone;
  const disabled = () => main()?.action.enabled === false;
  const closed = () => !!update()?.closed;
  const selected = () => !!main()?.selected;
  return (
    <View>
      <If when={info("update_lock")?.description}>{lock => <KitText variant="hint" class="px-3.5 pb-1 text-warning">{lock()}</KitText>}</If>
      <If when={main()}>{row => (
        <View class="relative w-full" testID={`row:${row().id}`}>
          <VersionTarget
            action={row().action}
            commands={props.commands}
            class="h-full w-full"
            wrapperClass="absolute inset-0"
            hint={closed() ? [row().value, row().description].filter(Boolean).join(". ") : undefined}
            checked={selected()}
            focusable={!closed()}
          />
          <View style={{ pointerEvents: "box-none" }} class={`min-h-14 w-full flex-row gap-3.5 pl-3.5 pr-2.5 pt-1 ${multi() ? "items-start" : "items-center"} ${multi() && !closed() ? "pb-0.5" : "pb-1"}`}>
            <View class={multi() ? "mt-3.5" : ""} importantForAccessibility="no" style={{ pointerEvents: "none" }}>
              <ChoiceMark checked={selected()} disabled={disabled()} />
            </View>
            <View class="min-w-0 flex-1" style={{ pointerEvents: "box-none" }}>
              <View class="min-h-12 min-w-0 flex-row items-center gap-2" style={{ pointerEvents: "box-none" }}>
                <View importantForAccessibility="no-hide-descendants" style={{ pointerEvents: "none" }}>
                  <KitText class={closed() ? "text-faint" : ""} style={{ fontWeight: 600 }}>{row().label}</KitText>
                </View>
                <If when={update()?.version} else={<KitText lines={1} class={`shrink ${closed() ? "text-faint" : "text-muted-foreground"}`}>{row().value}</KitText>}>
                  <VersionChip info={update()!} action={chip()?.action} selected={selected()} commands={props.commands} />
                </If>
              </View>
              <If when={row().description}><KitText variant="hint" class="-translate-y-2.5 text-muted-foreground">{row().description}</KitText></If>
              <If when={info(".work")}>{work => (
                <View class="-translate-y-2.5 gap-1.5" style={{ pointerEvents: "box-none" }}>
                  <View class="min-w-0 flex-row items-center gap-2" style={{ pointerEvents: "box-none" }}>
                    <If when={workTone() === "warning" || workTone() === "error"}><StatusMark state={workTone() === "error" ? "error" : "warning"} /></If>
                    <KitText variant="hint" class="min-w-0 flex-1">{work().description}</KitText>
                    <If when={command()?.action.id.endsWith(".stop")}>{() => <Pill action={command()!.action} commands={props.commands} />}</If>
                  </View>
                  <If when={progress(".progress")}>{bar => <ProgressTrack id={bar().id} label={bar().label} value={bar().value} tone={update()?.workHeld ? "faint" : undefined} />}</If>
                  <If when={info(".note")}>{note => <KitText variant="hint" class={note().tone === "warning" ? "text-warning" : "text-muted-foreground"}>{note().description}</KitText>}</If>
                  <If when={command()?.action.id.endsWith(".allow")}>{() => (
                    <View class="self-start"><Pill action={command()!.action} commands={props.commands} /></View>
                  )}</If>
                </View>
              )}</If>
            </View>
            <If when={sign()}>{item => <VersionSign row={item()} commands={props.commands} />}</If>
            <If when={update()?.installedLabel}>{label => (
              <View class="size-12 shrink-0 items-center justify-center" accessible accessibilityLabel={label()}>
                <Icon name="check" size={18} color={token("primary")} />
              </View>
            )}</If>
            <If when={progress(".ring")}>{ring => <UpdateRing row={ring()} />}</If>
          </View>
        </View>
      )}</If>
    </View>
  );
}

function VersionTarget(props: {
  action: Action; commands: Commands; children?: JSX.Element; class?: string; wrapperClass?: string;
  focusClass?: string; hint?: string; checked?: boolean; focusable?: boolean; insetIndication?: boolean;
}) {
  return (
    <ActionTarget
      action={props.action}
      focus={props.commands.focus()}
      focusAllowed={props.commands.focusAllowed()}
      busy={props.commands.pending() === props.action.id}
      focusable={props.commands.focusAllowed() && props.focusable !== false}
      hint={props.hint}
      checked={props.checked}
      wrapperClass={props.wrapperClass}
      class={props.class}
      focusClass={props.focusClass}
      indication={props.insetIndication ? false : undefined}
      onFocusIn={() => props.commands.focused(props.action.id)}
      onPress={() => props.commands.invoke(props.action.id)}
    >{props.children}</ActionTarget>
  );
}

function VersionChip(props: { info: UpdateChannel; action?: Action; selected: boolean; commands: Commands }) {
  const chip = () => (
    <View class={`relative h-7 min-w-0 flex-row items-center gap-1 rounded-full px-2.5 group-focus-visible/update-chip:outline-(--controller-stroke) group-focus-visible/update-chip:-outline-offset-(--controller-stroke) group-focus-visible/update-chip:outline-ring ${props.selected ? "bg-selection" : "bg-raised"}`}>
      <If when={props.info.newVersion}><Dot tone="warning" class="mr-0.5" /></If>
      <KitText variant="hint" lines={1} class={`shrink ${props.selected ? "text-primary" : "text-muted-foreground"}`} style={{ fontWeight: props.selected ? 600 : 500 }}>{props.info.version}</KitText>
      <If when={props.info.versionLink}><Icon name="external" size={15} color={token(props.selected ? "primary" : "muted-foreground")} /></If>
      <If when={!props.selected}><PaintedBorder class="rounded-full border-border group-focus-visible/update-chip:opacity-0" /></If>
      <If when={props.action && props.action.enabled !== false}><FocusWash shape="pill" /></If>
    </View>
  );
  return (
    <If when={props.action} else={
      <View class="min-w-0 shrink" accessible accessibilityLabel={[props.info.version, props.info.newVersionLabel].filter(Boolean).join(", ")}>{chip()}</View>
    }>{action => (
      <VersionTarget action={action()} commands={props.commands} class="group/update-chip min-h-12 min-w-0 justify-center" wrapperClass="min-w-0 shrink" focusClass="rounded-full" insetIndication>
        {chip()}
      </VersionTarget>
    )}</If>
  );
}

function VersionSign(props: { row: ActionRow; commands: Commands }) {
  const enabled = () => props.row.action.enabled !== false;
  return (
    <VersionTarget action={props.row.action} commands={props.commands} focusable={enabled()} class="group/update-sign size-12 items-center justify-center" wrapperClass="shrink-0" focusClass="rounded-full" insetIndication>
      <View class={`size-8 items-center justify-center rounded-full group-focus-visible/update-sign:outline-(--controller-stroke) group-focus-visible/update-sign:-outline-offset-(--controller-stroke) group-focus-visible/update-sign:outline-foreground ${enabled() ? "bg-primary" : "bg-border"}`}>
        <Icon name={props.row.icon ?? "download"} size={18} color={token(enabled() ? "primary-foreground" : "faint")} />
        <If when={enabled()}><FocusWash shape="pill" /></If>
      </View>
    </VersionTarget>
  );
}

function UpdateRing(props: { row: Extract<Row, { kind: "progress" }> }) {
  return (
    <View class="size-12 shrink-0 items-center justify-center" role="progressbar" accessible accessibilityLabel={props.row.label}>
      <Canvas class={`size-8 ${props.row.value === undefined ? "motion-safe:animate-spin" : ""}`} draw={ctx => {
        ctx.lineWidth = 3;
        ctx.beginPath();
        ctx.arc(16, 16, 14.5, 0, 2 * Math.PI);
        ctx.strokeStyle = token("border");
        ctx.stroke();
        ctx.beginPath();
        const start = -Math.PI / 2;
        ctx.arc(16, 16, 14.5, start, start + (props.row.value ?? 0.25) * 2 * Math.PI);
        ctx.strokeStyle = token("primary");
        ctx.stroke();
      }} />
    </View>
  );
}
