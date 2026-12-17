import { cleanup, effect, keymap, Scroll, signal, View } from "nsh";
import type { ScrollRef } from "nsh";
import { Button } from "nsh/base";
import type { Action, ActionRow, Dialog, InputRow, Row } from "../contract";
import { Rows } from "../rows";
import type { Commands } from "../rows";
import { ActionButton, ChoiceMark, Field, fieldHeight, toneClass, useRequestedFocus } from "../ui/controls";
import { FocusWash, GroupLabel, KitText, readingFocus, Rule, useSpToDp } from "../ui/kit";
import { launcherRipple } from "../ui/motion";
import { BindingDialogBody } from "./repair";
import type { SurfaceProps } from "./types";

type DialogProps = SurfaceProps & { dialog: Dialog };

const pane = "min-w-0 min-h-0 rounded-(--radius-panel) bg-card";
const emptyRows: Row[] = [];

function PaneHitTarget() {
  return <View class="absolute inset-0" focusable={false} importantForAccessibility="no" onPress={() => {}} />;
}

function PaneOutline() {
  return <View class="pointer-events-none absolute inset-0 rounded-(--radius-panel) border border-border" importantForAccessibility="no" />;
}

function DialogButton(props: { action: Action; commands: Commands; narrow?: boolean; editor?: boolean }) {
  const action = () => props.action;
  const link = () => props.editor && action().kind === "link";
  const appearance = () => {
    const kind = action().kind;
    if (link()) return "text";
    return kind === "primary" || kind === "danger" ? kind : "quiet";
  };
  return (
    <View class="min-w-0 shrink" onFocusIn={() => props.commands.focused(action().id)}>
      <ActionButton
        action={action()}
        density={props.commands.density}
        appearance={appearance()}
        navigationRole="button"
        focus={props.commands.focus()}
        focusAllowed={props.commands.focusAllowed()}
        busy={props.commands.pending() === action().id}
        height={48}
        pixelCentered
        padding={link() ? 10 : props.narrow ? 14 : 18}
        onPress={() => props.commands.invoke(action().id)}
      />
    </View>
  );
}

function DialogActions(props: { actions: Action[]; commands: Commands; editor?: boolean; onUp?: () => void }) {
  const reset = () => props.editor ? props.actions.find(action => action.kind === "link") : undefined;
  const focused = signal(false);
  effect(() => {
    const moveUp = props.onUp;
    if (moveUp && focused()) cleanup(keymap.bind("arrowup", moveUp, { forFocus: true }));
  });
  return (
    <View class={`shrink-0 flex-row flex-wrap items-center justify-end ${props.editor ? "mt-3 gap-2" : "mt-3.5 gap-2.5"}`}
      onFocusIn={() => focused.set(true)} onFocusOut={() => focused.set(false)}>
      <If when={reset()}>
        {action => (
          <>
            <DialogButton action={action()} commands={props.commands} editor />
            <View class="grow" />
          </>
        )}
      </If>
      <Each of={props.actions.filter(action => action !== reset())} key={action => action.id}>
        {action => (
          <DialogButton
            action={action()} commands={props.commands} editor={props.editor}
            narrow={props.editor && action().kind !== "primary"}
          />
        )}
      </Each>
    </View>
  );
}

function DialogBody(props: Pick<SurfaceProps, "commands" | "drafts"> & { rows: Row[]; editor?: boolean; submit?: Action }) {
  return (
    <>
      <Each of={props.rows} key={row => `${row.kind}:${row.id}`}>
        {item => {
          if (item().kind !== "text") {
            return <Rows rows={[item()]} commands={props.commands} drafts={props.drafts} submit={props.submit} />;
          }
          const row = () => {
            const current = item();
            return current.kind === "text" ? current : undefined;
          };
          const hint = () => props.editor || row()?.id === "update-later" || row()?.id === "installer-downloads-location";
          const color = () => row()?.tone ? toneClass(row()?.tone) : hint() ? "text-muted-foreground" : undefined;
          return (
            <View testID={`row:${item().id}`}>
              <If when={row()?.label}><KitText variant={hint() ? "hint" : "body"} class={color()}>{row()?.label}</KitText></If>
              <If when={row()?.value}><KitText variant={hint() ? "hint" : "body"} class={color()}>{row()?.value}</KitText></If>
              <If when={row()?.description}><KitText variant="hint" class={row()?.tone ? color() : "text-muted-foreground"}>{row()?.description}</KitText></If>
            </View>
          );
        }}
      </Each>
    </>
  );
}

function Editor(props: DialogProps & { field: InputRow; rows: Row[] }) {
  const panelPadding = 16;
  const viewportHeight = signal(Infinity);
  const headerHeight = signal(0);
  let scroll: ScrollRef | undefined;
  let measuredFieldHeight = fieldHeight;
  let fieldFocused = false;
  const spToDp = useSpToDp();
  const localFocus = signal<NonNullable<ReturnType<Commands["focus"]>>>();
  let focusRevision = -1;
  const moveFocus = (id: string) => localFocus.set({ id, revision: focusRevision-- });
  const commands: Commands = {
    ...props.commands,
    get density() { return props.commands.density; },
    focus: () => localFocus() ?? props.commands.focus(),
  };
  const inputHeight = () => {
    const available = viewportHeight() - headerHeight();
    // The original column gives the field the space left after the header and panel padding.
    // When that would make it too small to edit, retain its full height in the scrolling pane.
    return available < Math.max(40, spToDp(18) + 22) ? fieldHeight : Math.min(fieldHeight, available);
  };
  const submit = () => props.dialog.actions.find(action => action.fields?.includes(props.field.id));
  const body = () => props.rows.slice(1);
  const hasOtherFields = () => body().some(row => row.kind === "input");
  const invalid = () => body().some(row => row.kind === "text" && row.tone === "warning");
  function focusField() {
    fieldFocused = true;
    props.commands.focused(props.field.id);
  }
  return (
    <View
      testID={`dialog:${props.dialog.id}`} role="dialog" accessibilityLabel={props.dialog.title}
      class={`${pane} max-h-full w-full max-w-[480px] shrink self-center overflow-hidden`}
      style={{ padding: panelPadding }}
    >
      <PaneHitTarget />
      <Scroll ref={node => { scroll = node; }} testID={`editor-scroll:${props.dialog.id}`} class="min-h-0 shrink"
        onLayout={({ bounds }) => viewportHeight.set(bounds.size.height)}
        keyboardShouldPersistTaps="handled" scrollbar={false}>
        <View class="pb-3" onLayout={({ bounds }) => headerHeight.set(bounds.size.height)}>
          <KitText variant="title" role="header" testID={`editor-title:${props.dialog.id}`}>{props.dialog.title}</KitText>
          <If when={props.dialog.message}>
            <View class="mt-1.5">
              <KitText variant="hint" class="text-muted-foreground" testID={`editor-intro:${props.dialog.id}`}>{props.dialog.message}</KitText>
            </View>
          </If>
          <If when={hasOtherFields()}>
            <View class="mt-2.5">
              <KitText>{props.field.label}</KitText>
            </View>
          </If>
        </View>
        <View
          onFocusIn={focusField}
          onFocusOut={() => { fieldFocused = false; }}
          onLayout={({ bounds }) => {
            const height = bounds.size.height;
            // Android can scroll the focused field into view before it has its smaller IME height.
            // Once the shorter field fits with the heading, undo that resize-induced scroll.
            if (props.screen.viewport?.literalEditor && fieldFocused && height < measuredFieldHeight &&
              headerHeight() + height <= viewportHeight()) {
              scroll?.scrollTo({ y: 0, animated: false });
            }
            measuredFieldHeight = height;
          }}
        >
          <Field
            id={props.field.id}
            label={props.field.label}
            value={props.drafts.value(props.field)}
            placeholder={props.field.placeholder}
            prefix={props.field.prefix}
            height={inputHeight()}
            maxLength={props.field.maxLength}
            deferKeyboard={props.field.deferKeyboard}
            draftRevision={props.field.draftRevision}
            invalid={invalid()}
            literalKeyboard={props.screen.viewport?.literalEditor === true}
            density={props.commands.density}
            disabled={props.field.action?.enabled === false}
            focus={commands.focus()}
            onFocused={focusField}
            onDown={() => {
              const action = submit() ?? props.dialog.dismiss;
              if (action) moveFocus(action.id);
            }}
            onChange={value => props.drafts.set(props.field, value)}
            onSubmit={() => {
              const action = props.field.action ?? submit();
              if (action) props.commands.invoke(action.id);
            }}
          />
        </View>
        <View class="mt-1.5 gap-1">
          <DialogBody {...props} rows={body()} editor submit={submit()} />
        </View>
        <DialogActions actions={props.dialog.actions} commands={commands} editor
          onUp={props.screen.viewport?.literalEditor ? () => moveFocus(props.field.id) : undefined} />
      </Scroll>
      <PaneOutline />
    </View>
  );
}

function SettingOption(props: { row: ActionRow; commands: Commands }) {
  const action = () => props.row.action;
  const checked = () => props.row.checked ?? props.row.selected ?? false;
  const disabled = () => action().enabled === false;
  const ref = useRequestedFocus(action, props.commands.focus, () => !disabled());
  return (
    <View onFocusIn={() => props.commands.focused(action().id)}>
      <Button
        ref={ref}
        testID={`action:${action().id}`}
        role="radio"
        accessibilityLabel={action().accessibilityLabel ?? props.row.label ?? action().label}
        accessibilityHint={props.row.description}
        accessibilityState={{ checked: checked() }}
        disabled={disabled()}
        android={launcherRipple()}
        onPress={() => props.commands.invoke(action().id)}
        class={`group/launcher-indication min-h-[60px] w-full flex-row items-center gap-3.5 px-3.5 py-2.5 ${readingFocus}`}
      >
        <ChoiceMark checked={checked()} disabled={disabled()} />
        <View class="min-w-0 flex-1 gap-0.5">
          <KitText class={disabled() ? "text-faint" : undefined}>{props.row.label ?? action().label}</KitText>
          <If when={props.row.description}>
            <KitText variant="hint" class={disabled() ? "text-faint" : "text-muted-foreground"}>{props.row.description}</KitText>
          </If>
        </View>
        <If when={!disabled()}><FocusWash /></If>
      </Button>
    </View>
  );
}

function Picker(props: DialogProps & { rows: Row[] }) {
  return (
    <>
      <View class="min-h-14 flex-row items-center pl-4 pr-1">
        <KitText role="header" class="min-w-0 flex-1">{props.dialog.title}</KitText>
        <Each of={props.dialog.actions} key={action => action.id}>
          {action => <DialogButton action={action()} commands={props.commands} narrow />}
        </Each>
      </View>
      <Rule />
      <Scroll class="min-h-0 flex-1" contentClass="p-1.5" keyboardShouldPersistTaps="handled" scrollbar={false}>
        <If when={props.dialog.message}>
          <KitText variant="hint" class="px-3.5 pb-1.5 pt-2 text-muted-foreground">{props.dialog.message}</KitText>
        </If>
        <Each of={props.rows} key={row => `${row.kind}:${row.id}`}>
          {(row, index) => (
            <>
              <If when={index() > 0}><Rule inset={14} /></If>
              <If when={row().kind === "action"} else={<DialogBody {...props} rows={[row()]} />}>
                <SettingOption row={row() as ActionRow} commands={props.commands} />
              </If>
            </>
          )}
        </Each>
      </Scroll>
    </>
  );
}

function Alert(props: DialogProps & { rows: Row[] }) {
  return (
    <View
      testID={`dialog:${props.dialog.id}`}
      role={props.dialog.actions.some(action => action.kind === "danger") ? "alertdialog" : "dialog"}
      accessibilityLabel={props.dialog.title}
      accessibilityDescription={props.dialog.message}
      class={`${pane} w-full max-h-full shrink self-center gap-2.5 px-5 py-[18px] ${props.screen.viewport?.phone ? "" : "max-w-[436px]"}`}
    >
      <Scroll class="min-h-0 shrink" contentClass="gap-2.5" keyboardShouldPersistTaps="handled" scrollbar={false}>
        <If when={props.dialog.overline}>
          <GroupLabel>{props.dialog.overline}</GroupLabel>
        </If>
        <KitText variant="title" role="header">{props.dialog.title}</KitText>
        <If when={props.dialog.message}><KitText>{props.dialog.message}</KitText></If>
        <DialogBody {...props} />
      </Scroll>
      <DialogActions actions={props.dialog.actions} commands={props.commands} />
      <PaneOutline />
    </View>
  );
}

export function DialogSurface(props: DialogProps) {
  const rows = () => props.dialog.rows ?? emptyRows;
  const field = () => {
    const first = rows()[0];
    return first?.kind === "input" ? first : undefined;
  };
  const binding = () => props.dialog.id.startsWith("binding-picker-");
  const picker = () => props.dialog.presentation === "picker" || props.dialog.id === "settings.picker";
  const sheet = () => picker() || binding();
  const phone = () => props.screen.viewport?.phone === true;
  const insets = () => props.screen.viewport?.insets;
  // Drawers take their fixed width or fractional height before padding for system insets.
  const contentInsets = () => sheet() ? undefined : insets();
  const outer = () => field() ? "justify-start px-4 pt-3"
    : sheet() ? !binding() && phone() ? "justify-end" : "items-end"
    : `p-3 ${phone() ? "justify-end" : "justify-center"}`;
  function outside() {
    if (!field() && !sheet()) return;
    const dismiss = props.dialog.dismiss;
    if (dismiss) props.commands.invoke(dismiss.id);
  }
  return (
    <View class="absolute inset-0" style={{ pointerEvents: "box-none" }}>
      <View
        testID={`scrim:${props.dialog.id}`}
        class={`absolute inset-0 ${field() ? "" : sheet() ? "bg-[#00000080]" : "bg-scrim"}`}
        focusable={false}
        importantForAccessibility="no"
        onPress={outside}
      />
      <View
        class={`absolute ${outer()}`}
        style={{
          top: contentInsets()?.top ?? 0,
          right: contentInsets()?.right ?? 0,
          bottom: contentInsets()?.bottom ?? 0,
          left: contentInsets()?.left ?? 0,
          pointerEvents: "box-none",
        }}
      >
        <If when={sheet()} else={
          <If when={field()} else={<Alert {...props} rows={rows()} />}>
            {input => <Editor {...props} rows={rows()} field={input()} />}
          </If>
        }>
          <View
            class={binding() ? "h-full w-full max-w-[400px]" : phone() ? "h-[72%] w-full" : "h-full w-full max-w-[340px]"}
            style={{
              paddingTop: 8 + (insets()?.top ?? 0),
              paddingRight: 8 + (insets()?.right ?? 0),
              paddingBottom: 8 + (insets()?.bottom ?? 0),
              paddingLeft: 8 + (insets()?.left ?? 0),
              pointerEvents: "box-none",
            }}
          >
            <View
              testID={`dialog:${props.dialog.id}`} role="dialog" accessibilityLabel={props.dialog.title}
              class={`${pane} flex-1 overflow-hidden`}
            >
              <PaneHitTarget />
              <If when={binding()} else={<Picker {...props} rows={rows()} />}>
                <BindingDialogBody dialog={props.dialog} commands={props.commands} />
              </If>
              <PaneOutline />
            </View>
          </View>
        </If>
      </View>
    </View>
  );
}
