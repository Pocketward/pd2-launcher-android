export type Tone = "info" | "success" | "warning" | "error";
export type Density = "compact" | "touch";
export type Layout = "task" | "play" | "settings" | "details" | "repair" | "about";
export type CategoryIcon = "display" | "game" | "controls" | "files" | "app" | "help" | "download" | "retry" | "install" | "check";
export type RowStatus = "waiting" | "working" | "done" | "paused" | "failed" | "pending" | "error" | "warning";
export type ActionPresentation = "open" | "expand" | "inline" | "inline-action" | "note-action" | "select";

export interface Action {
  id: string;
  label: string;
  accessibilityLabel?: string;
  enabled?: boolean;
  kind?: "primary" | "secondary" | "danger" | "link" | "tonal" | "quiet";
  variant?: "slim" | "text";
  description?: string;
  tone?: Tone;
  autofocus?: boolean;
  /** IDs of nonsecret input rows in the same screen or dialog. */
  fields?: string[];
}

interface RowBase {
  id: string;
  label?: string;
  description?: string;
}

export interface ActionRow extends RowBase {
  kind: "action";
  value?: string;
  action: Action;
  selected?: boolean;
  checked?: boolean;
  expanded?: boolean;
  accessory?: Action;
  tone?: Tone;
  icon?: CategoryIcon;
  presentation?: ActionPresentation;
  status?: RowStatus;
  statusLabel?: string;
  progress?: number;
  dim?: boolean;
  news?: boolean;
  notes?: string[];
  cap?: string;
  minHeight?: number;
  focusable?: boolean;
  descriptionTone?: Tone | "faint";
}

export interface TextRow extends RowBase {
  kind: "text";
  value?: string;
  tone?: Tone;
  presentation?: "status" | "label" | "note" | "banner" | "gamepad-status";
  status?: RowStatus;
  statusLabel?: string;
  progress?: number;
  dim?: boolean;
  /** The checked files of this part that are not good, listed under it on a check screen. */
  files?: CheckedFile[];
}

export type CheckedFileState = "different" | "missing" | "unreadable" | "ignored";

export interface CheckedFile {
  /** Below the game folder: `Game.exe`, `ProjectD2/D2.dll`. */
  path: string;
  /** The localized part the file belongs to, when the row covers several: "Diablo II", "Lord of Destruction". */
  partLabel?: string;
  state: CheckedFileState;
  /** The localized state: "Different", "Missing", "Unreadable", "Ignored". */
  stateLabel: string;
}

export interface ToggleRow extends RowBase {
  kind: "toggle";
  label: string;
  value: boolean;
  action: Action;
  prominent?: boolean;
  indented?: boolean;
}

export interface ChoicesRow extends RowBase {
  kind: "choices";
  value?: string;
  options: Option[];
  action: Action;
  presentation?: "options" | "segmented" | "slim";
}

export interface InputRow extends RowBase {
  kind: "input";
  label: string;
  value?: string;
  placeholder?: string;
  draftRevision?: number;
  deferKeyboard?: boolean;
  action?: Action;
  prefix?: string;
  maxLength?: number;
}

export type Row = ActionRow | TextRow | ToggleRow | ChoicesRow | InputRow
  | (RowBase & { kind: "progress"; value?: number; valueLabel?: string })
  | (RowBase & { kind: "secret"; label: string; action?: Action; value?: never });

export interface Option {
  id: string;
  label: string;
  enabled?: boolean;
  description?: string;
  advice?: string;
  adviceDetail?: string;
}

export interface Step {
  id: string;
  label: string;
  state: "current" | "done" | "pending";
  action?: Action;
}

export interface Section {
  id: string;
  title?: string;
  description?: string;
  rows: Row[];
  rowRules?: boolean;
  leadingRule?: boolean;
  rulesBefore?: string[];
  presentation?: "notice" | "app-status" | "app-channel";
  updateChannel?: UpdateChannel;
  inlineConfirmation?: InlineConfirmation;
}

export interface Dialog {
  id: string;
  title: string;
  message?: string;
  rows?: Row[];
  actions: Action[];
  dismiss?: Action;
  presentation?: "alert" | "picker";
  cap?: string;
  overline?: string;
}

export interface Viewport {
  phone: boolean;
  fontScale: number;
  hideFlowBars?: boolean;
  insets?: Insets;
  /** Authored launcher sp values resolved to dp by the current Android text converter. */
  sp?: Record<string, number>;
  /** Natural Android ascent-to-descent height in pixels, keyed by authored sp and weight. */
  textMetrics?: Record<string, number>;
  density?: number;
  touchMode?: boolean;
  literalEditor?: boolean;
}

/** System safe area in dp when Android lets the surface draw behind it. */
export interface Insets {
  top: number;
  right: number;
  bottom: number;
  left: number;
}

export interface FlowChrome {
  stepTone?: "waiting" | "working" | "failed";
  stepLabel?: string;
  progress?: number;
  progressLabel?: string;
  figure?: FlowFigure;
  /** IDs of actions already present on this screen. */
  startAction?: string;
  endAction?: string;
  /** Several corner actions, from the outer edge inward at the start and inward to the outer edge at the
   * end; they replace `startAction` and `endAction`. */
  startActions?: string[];
  endActions?: string[];
}

export interface FlowFigure {
  value?: number;
  valueLabel?: string;
  caption?: string;
  tone?: Tone;
  dim?: boolean;
  moving?: boolean;
  preview?: InstallPreview;
}

/** Localized chrome for the installer preview. Android supplies the live pixels independently. */
export interface InstallPreview {
  title: string;
  enlarge: string;
  close: string;
}

export interface PlayChrome {
  state: "idle" | "working" | "failed";
  stats?: PlayStats;
  versionBadge?: string;
}

export interface PlayStats {
  realm: "online" | "slow" | "down" | "unknown";
  label: string;
  accessibilityLabel: string;
  count?: string;
  countLabel?: string;
}

/** Measured column geometry in dp for the selected Controller Bindings display. */
export interface ControlsGeometry {
  leftWidth: number;
  bindingWidth: number;
  leftHintHeight: number;
}

export interface UpdateChannel {
  version?: string;
  versionAction?: string;
  versionLink?: boolean;
  newVersion?: boolean;
  newVersionLabel?: string;
  closed?: boolean;
  installedLabel?: string;
  workTone?: Tone;
  workHeld?: boolean;
}

export interface InlineConfirmation {
  afterRow: string;
  message: string;
  actions: string[];
}

export interface Screen {
  id: string;
  title: string;
  subtitle?: string;
  brand?: string;
  density?: Density;
  layout?: Layout;
  steps?: Step[];
  sections: Section[];
  actions: Action[];
  headerActions?: Action[];
  back?: Action;
  feedback?: { message: string; tone?: Tone };
  dialog?: Dialog;
  navigation?: { label?: string; rows: ActionRow[]; selected?: string; detailFocus?: string };
  focus?: { id: string; revision: number };
  focusFallback?: Record<string, string>;
  viewport?: Viewport;
  flow?: FlowChrome;
  play?: PlayChrome;
  controls?: ControlsGeometry;
  /** The launcher host increments this for each new presentation state. */
  revision: number;
}

export type ActionValue = string | boolean | Record<string, string>;
export type ActionRequest = { id: string; revision: number; value?: ActionValue };

export interface LauncherHost {
  on<T>(name: string, listener: (value: T) => void): () => void;
  call<T>(name: string, data?: ActionRequest): Promise<T>;
}
