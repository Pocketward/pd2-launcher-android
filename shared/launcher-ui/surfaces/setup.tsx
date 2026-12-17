import { platform, View } from "nsh";
import { Button, Progress } from "nsh/base";
import type { Action, CheckedFile, CheckedFileState, Row } from "../contract";
import { Rows } from "../rows";
import type { Commands } from "../rows";
import { usePixelCenteredContent } from "../ui/centering";
import { ActionTarget, Choice, ChoiceGroup } from "../ui/controls";
import { FocusBorder, FocusWash, insetFocus, KitText, readingFocus } from "../ui/kit";
import { launcherRipple } from "../ui/motion";
import { FlowRule, FlowScaffold, FlowStatusMark } from "./scaffold";
import type { SurfaceProps } from "./types";

type ChoiceRow = Extract<Row, { kind: "choices" }>;
type EvidenceRow = Extract<Row, { kind: "text" | "action" }>;

const readingStop = readingFocus;

export function SetupSurface(props: SurfaceProps) {
  const evidence = () => props.screen.sections.flatMap(section => section.rows);
  return (
    <FlowScaffold screen={props.screen} store={props.store} commands={props.commands} drafts={props.drafts}>
      <View testID="setup-evidence">
        <Each of={evidence()} key={row => `${row.kind}:${row.id}`}>
          {(row, index) => (
            <>
              <If when={isEvidence(row()) && isEvidence(evidence()[index() - 1]) && row().id !== "source-status"}>
                <FlowRule />
              </If>
              <SetupRow row={row()} screenId={props.screen.id} commands={props.commands} drafts={props.drafts} />
            </>
          )}
        </Each>
      </View>
    </FlowScaffold>
  );
}

function isEvidence(row?: Row): row is EvidenceRow {
  return !!row && (row.kind === "text" || row.kind === "action") && row.status !== undefined;
}

function SetupRow(props: Pick<SurfaceProps, "commands" | "drafts"> & { row: Row; screenId: string }) {
  const row = () => props.row;
  const indent = () => props.screenId === "source" ? "ml-11" : "";
  switch (props.row.kind) {
    case "text":
    case "action": {
      const current = () => {
        const value = row();
        return value.kind === "text" || value.kind === "action" ? value : undefined;
      };
      return (
        <If when={current()}>{item => (
          <If when={isEvidence(item())} else={<SetupNotice row={item()} screenId={props.screenId} commands={props.commands} indent={indent()} />}>
            <Evidence row={item()} commands={props.commands} indent={indent()} />
          </If>
        )}</If>
      );
    }
    case "choices": {
      const choice = () => {
        const value = row();
        return value.kind === "choices" ? value : undefined;
      };
      return <If when={choice()}>{value => <SourceChoices row={value()} commands={props.commands} />}</If>;
    }
    case "progress": {
      const progress = () => {
        const value = row();
        return value.kind === "progress" ? value : undefined;
      };
      return (
        <If when={progress()}>{item => (
          <View class="mx-1 mb-1 mt-3"><EvidenceProgress id={item().id} value={item().value} /></View>
        )}</If>
      );
    }
    default:
      return <Rows rows={[row()]} commands={props.commands} drafts={props.drafts} />;
  }
}

function Evidence(props: { row: EvidenceRow; commands: Commands; indent: string }) {
  const row = () => props.row;
  const dim = () => row().status === "pending";
  const problem = () => row().status === "warning" || row().status === "error" || row().status === "failed" || row().status === "paused";
  const mark = () => {
    const status = row().status;
    return status === "failed" ? "error" : status === "paused" ? "warning" : status ?? "pending";
  };
  const action = () => evidenceAction(row());
  const passed = () => row().id === "passed" ? action() : undefined;
  const expanded = () => {
    const item = row();
    return item.kind === "action" && item.selected === true;
  };
  const details = () => row().description?.split("\n") ?? [];
  const files = () => {
    const item = row();
    return item.kind === "text" ? item.files ?? [] : [];
  };
  const layout = `${readingStop} min-h-14 w-full flex-row items-center gap-3.5 px-1 py-2`;
  return (
    <View testID={`row:${row().id}`} class={props.indent}>
      <If when={passed()} else={
        <View testID={`reading-stop:${row().id}`} focusable={props.commands.focusAllowed() && !action()} class={layout}>
          {/* A row with files keeps its mark beside the part's name, not centered on the list. */}
          <View class={files().length > 0 ? "self-start" : ""} style={files().length > 0 ? { marginTop: 4.5 } : undefined}>
            <FlowStatusMark tone={mark()} label={row().statusLabel} />
          </View>
          <View class="min-w-0 flex-1 gap-0.5">
            <KitText variant="body" class={dim() ? "text-faint" : "text-foreground"}>{row().label}</KitText>
            <Each of={details()}>{(detail) => (
              <KitText variant="hint" class={dim() ? "text-faint" : problem() ? "text-foreground" : "text-muted-foreground"}>{detail()}</KitText>
            )}</Each>
            <If when={files().length > 0}><FileList id={row().id} files={files()} /></If>
          </View>
          <If when={action()}>{button => <EvidenceAction action={button()} commands={props.commands} />}</If>
        </View>
      }>{button => (
        <View onFocusIn={() => props.commands.focused(button().id)}>
          <Button
            testID={`action:${button().id}`}
            accessibilityLabel={row().label}
            accessibilityHint={button().label}
            accessibilityState={{ expanded: expanded() }}
            disabled={button().enabled === false}
            focusable={props.commands.focusAllowed()}
            android={launcherRipple()}
            onPress={() => props.commands.invoke(button().id)}
            class={`group/launcher-indication ${layout}`}
          >
            <FlowStatusMark tone={mark()} label={row().statusLabel} />
            <KitText variant="body" class="min-w-0 flex-1 text-foreground">{row().label}</KitText>
            <KitText variant="hint" class="mr-2.5 text-primary">{button().label}</KitText>
            <If when={button().enabled !== false}><FocusWash /></If>
          </Button>
        </View>
      )}</If>
      <If when={row().progress !== undefined}>
        <View class="ml-[38px] mr-1 pb-2.5"><EvidenceProgress id={`${row().id}-progress`} value={row().progress} thin /></View>
      </If>
    </View>
  );
}

const fileInk: Record<CheckedFileState, string> = {
  different: "text-warning",
  missing: "text-destructive",
  unreadable: "text-destructive",
  ignored: "text-muted-foreground",
};

// The files of one part that are not good: what its Ignore keeps and its Fix replaces. The part row
// stays one reading stop, so a long list costs a controller one press.
function FileList(props: { id: string; files: CheckedFile[] }) {
  return (
    <View testID={`files:${props.id}`} class="mt-1.5 gap-1">
      <Each of={props.files} key={file => file.path}>{file => (
        <View testID={`file:${props.id}:${file().path}`} class="min-h-5 flex-row items-start gap-3">
          <View class="min-w-0 flex-1 flex-row flex-wrap items-baseline" style={{ columnGap: 6 }}>
            <KitText variant="hint" class={file().state === "ignored" ? "text-muted-foreground" : "text-foreground"}>{file().path}</KitText>
            <If when={file().partLabel}><KitText variant="hint" class="text-faint">{file().partLabel}</KitText></If>
          </View>
          <KitText variant="hint" lines={1} class={`shrink-0 ${fileInk[file().state]}`}>{file().stateLabel}</KitText>
        </View>
      )}</Each>
    </View>
  );
}

function SetupNotice(props: { row: EvidenceRow; commands: Commands; indent: string; screenId: string }) {
  const row = () => props.row;
  const action = () => evidenceAction(row());
  const banner = () => row().id === "stop-note" || (row().tone === "error" && row().id !== "logs")
    || (platform.desktop && row().kind === "text" && row().presentation === "banner");
  const detail = () => platform.desktop ? row().description : undefined;
  const bannerPlacement = () => {
    if (props.indent) return "ml-12 mt-1 mb-2";
    return row().id === "stop-note" || row().id === "install-problem" ? "mt-3" : "mt-2";
  };
  const actionPlacement = () => {
    if (row().id === "folder-picker") return "ml-12 mb-2 mt-1";
    if (row().id === "logs") {
      if (props.screenId === "download") return "mb-2";
      return props.screenId === "install" ? "mt-1" : "mt-2";
    }
    return "my-1";
  };
  if (props.row.id === "network") {
    return (
      <View testID="row:network" class="mt-2">
        <KitText variant="hint" class="px-2.5 text-warning">{row().label}</KitText>
        <If when={action()}>{button => <EvidenceAction action={button()} commands={props.commands} />}</If>
      </View>
    );
  }
  return (
    <If when={banner()} else={
      <If when={action()} else={
        <View testID={`row:${row().id}`} focusable={props.commands.focusAllowed()} class={`${readingStop} px-1 py-2 ${props.indent}`}>
          <KitText variant="hint" class="text-muted-foreground">{row().label}</KitText>
          <If when={row().value}><KitText variant="body">{row().value}</KitText></If>
          <If when={detail()}><KitText variant="body">{detail()}</KitText></If>
        </View>
      }>{button => (
        <View class={actionPlacement()}>
          <EvidenceAction action={button()} commands={props.commands} wide={row().id === "folder-picker"} />
          <If when={row().description}>
            <KitText variant="hint" class={`px-2.5 ${row().tone === "success" ? "text-primary" : row().tone === "error" ? "text-destructive" : "text-muted-foreground"}`}>{row().description}</KitText>
          </If>
        </View>
      )}</If>
    }>
      <View
        testID={`row:${row().id}`}
        focusable={props.commands.focusAllowed() && !action()}
        class={`group/launcher-focus relative min-h-14 flex-row items-center gap-2.5 overflow-hidden rounded-(--radius-panel) bg-raised py-2 pl-3.5 pr-1.5 ${bannerPlacement()}`}
      >
        <View
          class={`absolute bottom-0 left-0 top-0 w-[3px] ${row().tone === "error" ? "bg-destructive" : platform.desktop && row().tone === "warning" ? "bg-warning" : "bg-muted-foreground"}`}
          importantForAccessibility="no"
        />
        <View class="min-w-0 flex-1">
          <KitText variant="hint" class="text-foreground">{row().label}</KitText>
          <If when={detail()}><KitText variant="hint" class="text-muted-foreground">{detail()}</KitText></If>
        </View>
        <If when={action()}>{button => <EvidenceAction action={button()} commands={props.commands} />}</If>
        <FocusBorder />
      </View>
    </If>
  );
}

function evidenceAction(row?: EvidenceRow): Action | undefined {
  return row?.kind === "action" ? row.action : undefined;
}

function EvidenceProgress(props: { id: string; value?: number; thin?: boolean }) {
  return (
    <Progress
      testID={`progress:${props.id}`}
      value={props.value === undefined ? undefined : props.value * 100}
      indeterminate={props.value === undefined}
      trackClass={`${props.thin ? "h-[3px]" : "h-1.5"} overflow-hidden rounded-full bg-border`}
      indicatorClass={`h-full rounded-full bg-primary ${props.value === undefined ? "w-1/4 motion-safe:animate-pulse" : ""}`}
    />
  );
}

function EvidenceAction(props: { action: Action; commands: Commands; wide?: boolean }) {
  const action = () => props.action;
  const enabled = () => action().enabled !== false;
  const link = () => action().kind === "link";
  const center = usePixelCenteredContent();
  return (
    <ActionTarget
      action={action()}
      role="button"
      busy={props.commands.pending() === action().id}
      focus={props.commands.focus()}
      focusAllowed={props.commands.focusAllowed()}
      onFocusIn={() => props.commands.focused(action().id)}
      onPress={() => props.commands.invoke(action().id)}
      onLayout={link() ? undefined : center.containerLayout}
      wrapperClass={props.wide ? "w-full rounded-full" : link() ? "self-start rounded-(--radius)" : "rounded-full"}
      indication={link() ? { shape: "small" } : { shape: "pill", insideBorder: true }}
      focusClass={`${link() ? "rounded-(--radius)" : "rounded-full"} focus-visible:bg-raised ${insetFocus}`}
      class={`justify-center ${link() ? "min-h-12 items-start px-2.5" : `min-w-12 items-center rounded-full border border-border overflow-hidden ${props.wide ? "min-h-[52px] w-full px-[21px]" : "min-h-11 px-[17px]"}`}`}
    >
      <KitText
        variant={link() ? "body" : "button"}
        lines={1}
        class={`${link() ? "" : "text-center"} ${!enabled() ? "text-faint" : link() ? "text-primary" : "text-foreground"}`}
        style={link() ? undefined : center.style()}
        onLayout={link() ? undefined : center.contentLayout}
      >
        {action().label}
      </KitText>
    </ActionTarget>
  );
}

function SourceChoices(props: { row: ChoiceRow; commands: Commands }) {
  return (
    <ChoiceGroup presentation="tinted" label={props.row.action.label}>
      <Each of={props.row.options} key={option => option.id}>{option => {
        const enabled = () => props.row.action.enabled !== false && option().enabled !== false;
        const selected = () => props.row.value === option().id;
        const labelStyle = () => enabled() ? "text-foreground" : "text-faint";
        const descriptionStyle = () => enabled() ? "text-muted-foreground" : "text-faint";
        return (
          <View>
            <View onFocusIn={() => props.commands.focused(props.row.action.id)}>
              <Choice
                id={`${props.row.id}:${option().id}`}
                checked={selected()}
                disabled={!enabled()}
                focusAllowed={props.commands.focusAllowed()}
                density={props.commands.density}
                label={option().label}
                description={option().description}
                presentation="tinted"
                onSelect={() => props.commands.invoke(props.row.action.id, option().id)}
              >
                <View class="min-w-0 flex-1">
                  <KitText variant="body" class={labelStyle()}>{option().label}</KitText>
                  <If when={option().description}>
                    <KitText variant="hint" testID={`option-description:${props.row.id}:${option().id}`} class={descriptionStyle()}>{option().description}</KitText>
                  </If>
                </View>
              </Choice>
            </View>
            <If when={option().advice}>
              <View class="ml-12 pb-1.5">
                <KitText variant="hint" class="text-warning">{option().advice}</KitText>
                <If when={option().adviceDetail}><KitText variant="hint" class="text-muted-foreground">{option().adviceDetail}</KitText></If>
              </View>
            </If>
          </View>
        );
      }}</Each>
    </ChoiceGroup>
  );
}
