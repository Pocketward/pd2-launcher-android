import { effect, nativeComponent, signal } from "nsh";
import type { NativeComponentRef } from "nsh";

interface LiteralProps {
  value: string;
  label: string;
  placeholder?: string;
  limit?: number;
  draftRevision?: number;
  fontDp: number;
  disabled: boolean;
}

const NativeLiteralInput = nativeComponent<LiteralProps, { change: string; editorFocus: null; submit: null; down: null }>("pd2-literal-input", {
  props: ["limit", "value", "draftRevision", "label", "placeholder", "fontDp", "disabled"],
  events: ["change", "editorFocus", "submit", "down"],
});

export function LiteralInput(props: LiteralProps & {
  id: string;
  request?: { revision: number };
  deferKeyboard?: boolean;
  onChange: (value: string) => void;
  onFocused?: () => void;
  onDown?: () => void;
  onSubmit: () => void;
}) {
  const native = signal<NativeComponentRef>();
  let lastRevision: number | undefined;
  effect(() => {
    const node = native();
    const request = props.request;
    if (!node || !request || props.disabled || request.revision === lastRevision) return;
    const openKeyboard = lastRevision === undefined && !props.deferKeyboard;
    lastRevision = request.revision;
    node.reveal({ vertical: "nearest", animated: false });
    node.command("activate", openKeyboard);
  });
  return <NativeLiteralInput
    ref={native} testID={`literal-input:${props.id}`} importantForAccessibility="no"
    class="min-w-0 flex-1 self-stretch" value={props.value} label={props.label}
    placeholder={props.placeholder} limit={props.limit} draftRevision={props.draftRevision}
    fontDp={props.fontDp} disabled={props.disabled}
    onChange={props.onChange} onEditorFocus={() => props.onFocused?.()} onSubmit={props.onSubmit} onDown={props.onDown}
  />;
}
