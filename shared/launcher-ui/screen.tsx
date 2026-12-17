import { Text, View } from "nsh";
import type { JSX } from "nsh";
import type { Dialog, Screen } from "./contract";
import type { Commands } from "./rows";
import { createDrafts } from "./screen-store";
import type { ScreenStore } from "./screen-store";
import { AboutSurface } from "./surfaces/about";
import { DetailsDialog, DetailsSurface } from "./surfaces/details";
import { DialogSurface } from "./surfaces/dialog";
import { PlaySurface } from "./surfaces/play";
import { RepairSurface } from "./surfaces/repair";
import { SettingsSurface } from "./surfaces/settings";
import { SetupSurface } from "./surfaces/setup";
import type { SurfaceProps } from "./surfaces/types";

const surfaces = {
  about: AboutSurface,
  details: DetailsSurface,
  play: PlaySurface,
  repair: RepairSurface,
  settings: SettingsSurface,
  task: SetupSurface,
} satisfies Record<NonNullable<Screen["layout"]>, (props: SurfaceProps) => JSX.Element>;

interface ScreenProps {
  screen: Screen;
  store: ScreenStore;
}

// App keys the surface by screen ID, so drafts and focus survive same-page updates.
export function LauncherScreen(props: ScreenProps) {
  const scope = `screen:${props.screen.id}`;
  const drafts = createDrafts();
  const Surface = surfaces[props.screen.layout ?? "task"];
  // Play and the Controls scrim draw beneath the system bars and inset their content separately.
  const insets = () => props.screen.layout === "play" || props.screen.id === "launcher-controls" ? undefined : props.screen.viewport?.insets;
  const commands: Commands = {
    get density() { return props.screen.density ?? "touch"; },
    pending: props.store.pending,
    focus: () => props.store.restoreFocus() ?? props.screen.focus,
    focusAllowed: () => !props.screen.dialog,
    invoke: (id, value) => { void props.store.dispatch(scope, id, drafts, value); },
    focused: id => props.store.focused(scope, id),
  };
  return (
    <View
      class="min-h-0 flex-1 bg-background"
      testID={`screen:${props.screen.id}`}
      style={{
        pointerEvents: props.screen.dialog ? "none" : "auto",
        paddingTop: insets()?.top, paddingRight: insets()?.right,
        paddingBottom: insets()?.bottom, paddingLeft: insets()?.left,
      }}
      accessibilityElementsHidden={!!props.screen.dialog}
      importantForAccessibility={props.screen.dialog ? "no-hide-descendants" : "auto"}
    >
      <Surface screen={props.screen} store={props.store} commands={commands} drafts={drafts} />
      <If when={!props.screen.dialog && props.store.problem() === "action"}>
        <Text role="alert" accessibilityLiveRegion="assertive" class="text-base text-destructive">Could not complete the action.</Text>
      </If>
    </View>
  );
}

function dialogFocus(screen: Screen, dialog: Dialog, openedAt: number) {
  const rows = dialog.rows ?? [];
  const safe = dialog.actions.filter(action => action.enabled !== false && action.kind !== "danger");
  const rowActions = rows.flatMap(row => {
    const primary = "action" in row ? row.action : undefined;
    const accessory = row.kind === "action" ? row.accessory : undefined;
    return [primary, accessory].filter(action => action && action.enabled !== false && action.kind !== "danger");
  });
  const explicit = screen.focus;
  const fields = rows.filter(row => row.kind === "input");
  if (explicit && (fields.some(field => field.id === explicit.id)
    || [...safe, ...rowActions].some(action => action?.id === explicit.id))) return explicit;
  // Settings lists open on the first available row. A binding drawer opens on the current binding.
  const settingsPicker = dialog.presentation === "picker" && !dialog.id.startsWith("binding-picker-");
  const preferred = fields[0]?.id ?? (settingsPicker ? rowActions[0]?.id : undefined)
    ?? [...safe, ...rowActions].find(action => action?.autofocus)?.id
    ?? safe.find(action => action.id === dialog.dismiss?.id)?.id ?? safe[0]?.id;
  return preferred ? { id: preferred, revision: openedAt } : undefined;
}

export function LauncherDialog(props: ScreenProps & { dialog: Dialog }) {
  const scope = `dialog:${props.screen.id}:${props.dialog.id}`;
  const openedAt = props.screen.revision;
  const drafts = createDrafts();
  const commands: Commands = {
    get density() { return props.screen.density ?? "touch"; },
    pending: props.store.pending,
    focus: () => dialogFocus(props.screen, props.dialog, openedAt),
    focusAllowed: () => true,
    invoke: (id, value) => { void props.store.dispatch(scope, id, drafts, value); },
    focused: id => props.store.focused(scope, id),
  };
  const experimentalDriver = props.screen.id === "not-supported" && props.dialog.id === "experimental-driver";
  return (
    <View class="absolute inset-0">
      <If when={experimentalDriver} else={
        <DialogSurface screen={props.screen} dialog={props.dialog} store={props.store} commands={commands} drafts={drafts} />
      }>
        <DetailsDialog screen={props.screen} store={props.store} commands={commands} drafts={drafts} />
      </If>
      <If when={props.store.problem() === "action"}>
        <Text role="alert" accessibilityLiveRegion="assertive" class="absolute bottom-0 text-base text-destructive">Could not complete the action.</Text>
      </If>
    </View>
  );
}
