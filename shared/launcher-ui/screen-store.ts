import { signal } from "nsh";
import type { Accessor } from "nsh";
import type { Action, ActionRequest, ActionValue, InputRow, LauncherHost, Row, Screen } from "./contract";

const SNAPSHOT = "launcher.snapshot";
const INVOKE = "launcher.action";
const UPDATE = "launcher.screen";

export type Drafts = ReturnType<typeof createDrafts>;

export function createDrafts() {
  const edits = signal(new Map<string, { original: string; revision: number; value: string }>());
  return {
    value(row: InputRow) {
      const original = row.value ?? "";
      const edit = edits().get(row.id);
      return edit?.original === original && edit.revision === (row.draftRevision ?? 0) ? edit.value : original;
    },
    set(row: InputRow, value: string) {
      const updated = new Map(edits());
      updated.set(row.id, { original: row.value ?? "", revision: row.draftRevision ?? 0, value });
      edits.set(updated);
    },
  };
}

interface Scope {
  id: string;
  actions: Action[];
  rows: Row[];
}

export function actionScope(screen: Screen): Scope {
  const dialog = screen.dialog;
  if (dialog) {
    return {
      id: `dialog:${screen.id}:${dialog.id}`,
      actions: [...dialog.actions, ...(dialog.dismiss ? [dialog.dismiss] : [])],
      rows: dialog.rows ?? [],
    };
  }
  return {
    id: `screen:${screen.id}`,
    actions: [
      ...screen.actions,
      ...screen.headerActions ?? [],
      ...screen.steps?.flatMap(step => step.action ? [step.action] : []) ?? [],
      ...(screen.back ? [screen.back] : []),
    ],
    rows: [...screen.sections.flatMap(section => section.rows), ...screen.navigation?.rows ?? []],
  };
}

function rowAction(row: Row) {
  return "action" in row ? row.action : undefined;
}

function findCommand(scope: Scope, id: string) {
  const row = scope.rows.find(item => rowAction(item)?.id === id);
  const accessory = scope.rows.find(item => item.kind === "action" && item.accessory?.id === id);
  const action = row ? rowAction(row)
    : accessory?.kind === "action" ? accessory.accessory
    : scope.actions.find(item => item.id === id);
  return { action, row };
}

function actionRequest(scope: Scope, id: string, value: ActionValue | undefined, drafts: Drafts): Omit<ActionRequest, "revision"> | undefined {
  const { action, row } = findCommand(scope, id);
  if (!action || action.enabled === false) return;

  // Choices and toggles only send a value accepted by the latest projection.
  if (row?.kind === "choices") {
    if (typeof value !== "string" || !row.options.some(option => option.id === value && option.enabled !== false)) return;
    return { id, value };
  }
  if (row?.kind === "toggle") return typeof value === "boolean" ? { id, value } : undefined;
  if (row?.kind === "input") return { id, value: drafts.value(row) };

  // A native secret action may open a native form. JS never serializes it as a field.
  if (row?.kind === "secret" || !action.fields?.length) return { id };
  const fields = new Map<string, string>();
  for (const field of action.fields) {
    const input = scope.rows.find(item => item.kind === "input" && item.id === field);
    if (!input || input.kind !== "input") return;
    fields.set(field, drafts.value(input));
  }
  return { id, value: Object.fromEntries(fields) };
}

export function createScreenStore(host: LauncherHost) {
  const screen = signal<Screen>();
  const pending = signal<string>();
  const restoreFocus = signal<Screen["focus"]>();
  const offsets = new Map<string, number>();
  const emptyDrafts = createDrafts();
  let lastPageAction: string | undefined;
  let dialogOpener: string | undefined;
  const problem = signal<"load" | "action">();
  let focusedControl: { scope: string; id: string } | undefined;
  let parkedFocus: { scope: string; id: string } | undefined;
  let connected = false;

  function receive(next: Screen | null | undefined) {
    if (!connected || !next || typeof next.id !== "string" || typeof next.title !== "string"
      || !Number.isSafeInteger(next.revision) || !Array.isArray(next.sections) || !Array.isArray(next.actions)) return;
    const previous = screen();
    if (previous && next.revision <= previous.revision) return;
    if (previous?.id !== next.id) {
      lastPageAction = undefined;
      dialogOpener = undefined;
      focusedControl = undefined;
      parkedFocus = undefined;
      restoreFocus.set(undefined);
    } else if (previous && !previous.dialog && next.dialog) {
      dialogOpener = lastPageAction;
      parkedFocus = undefined;
      restoreFocus.set(undefined);
    } else if (previous?.dialog && !next.dialog) {
      const hasNewFocus = next.focus && next.focus.revision !== previous.focus?.revision;
      restoreFocus.set(dialogOpener && !hasNewFocus ? { id: dialogOpener, revision: next.revision } : undefined);
      dialogOpener = undefined;
    } else if (previous?.focus?.revision !== next.focus?.revision) {
      parkedFocus = undefined;
      restoreFocus.set(undefined);
    } else if (focusedControl) {
      const scope = actionScope(next);
      const fallback = next.focusFallback?.[focusedControl.id];
      const current = findCommand(scope, focusedControl.id).action;
      const stillParked = parkedFocus?.scope === scope.id && parkedFocus.id === focusedControl.id;
      const lostControl = !current || current.enabled === false;
      if (fallback && fallback !== focusedControl.id && scope.id === focusedControl.scope && (lostControl || stillParked)) {
        const target = findCommand(scope, fallback).action;
        if (target && target.enabled !== false) {
          parkedFocus = next.focusFallback?.[fallback] === fallback ? { scope: scope.id, id: fallback } : undefined;
          restoreFocus.set({ id: fallback, revision: next.revision });
        }
      } else if (!fallback) {
        parkedFocus = undefined;
      }
    }
    problem.set(undefined);
    screen.set(next);
  }

  function connect() {
    connected = true;
    // Android may first send its screen as an event while the initial snapshot is in flight.
    const unsubscribe = host.on<Screen>(UPDATE, next => receive(next));
    void host.call<Screen | null>(SNAPSHOT)
      .then(next => receive(next))
      .catch(() => {
        if (connected && !screen()) problem.set("load");
      });
    return () => {
      connected = false;
      unsubscribe();
    };
  }

  async function dispatch(expectedScope: string, id: string, drafts: Drafts, value?: ActionValue) {
    const active = screen();
    if (!active || pending()) return;
    const scope = actionScope(active);
    if (scope.id !== expectedScope) return;
    const request = actionRequest(scope, id, value, drafts);
    if (!request) return;

    if (!active.dialog) lastPageAction = id;
    problem.set(undefined);
    pending.set(id);
    try {
      receive(await host.call<Screen | null | undefined>(INVOKE, { ...request, revision: active.revision }));
    } catch {
      if (connected && screen()?.revision === active.revision) problem.set("action");
    } finally {
      if (connected) pending.set(undefined);
    }
  }

  function focused(scope: string, id: string) {
    const active = screen();
    if (!active || actionScope(active).id !== scope) return;
    focusedControl = { scope, id };
    if (parkedFocus?.scope !== scope || parkedFocus.id !== id) parkedFocus = undefined;
  }

  function back() {
    const active = screen();
    if (!active) return false;
    const action = active.dialog ? active.dialog.dismiss : active.back;
    if (action && action.enabled !== false) void dispatch(actionScope(active).id, action.id, emptyDrafts);
    return !!active.dialog || (!!action && action.enabled !== false);
  }

  async function stepSettings(direction: -1 | 1) {
    const active = screen();
    const menu = active?.navigation;
    if (!active || active.layout !== "settings" || active.dialog || !menu || pending()) return;
    const index = menu.rows.findIndex(row => row.id === menu.selected);
    if (index < 0) return;
    const row = menu.rows[index + direction];
    if (!row || row.action.enabled === false) return;
    await dispatch(actionScope(active).id, row.action.id, emptyDrafts);
    // A shoulder opens the adjacent category and moves into its first setting.
    const next = screen();
    const detail = next?.navigation?.detailFocus;
    if (next && !next.dialog && next.navigation?.selected === row.id && detail) {
      restoreFocus.set({ id: detail, revision: next.revision });
    }
  }

  const current: Accessor<Screen | undefined> = screen;
  return { current, pending, problem, connect, dispatch, back, stepSettings, focused, restoreFocus, offsets };
}

export type ScreenStore = ReturnType<typeof createScreenStore>;
