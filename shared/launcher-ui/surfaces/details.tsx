import { Scroll, View } from "nsh";
import { KitText } from "../ui/kit";
import { DetailButton, DetailHeader } from "./details/controls";
import { DriverPage } from "./details/gpu";
import { LootFilters } from "./details/loot";
import type { SurfaceProps } from "./types";

export function DetailsSurface(props: SurfaceProps) {
  return (
    <View class="min-h-0 flex-1 bg-background">
      <DetailHeader screen={props.screen} commands={props.commands} />
      <If when={props.screen.id === "settings-gpu"} else={
        <LootFilters screen={props.screen} commands={props.commands} />
      }>
        <DriverPage screen={props.screen} commands={props.commands} />
      </If>
    </View>
  );
}

export function DetailsDialog(props: SurfaceProps) {
  const dialog = () => props.screen.dialog;
  const experimental = () => dialog()?.rows?.find(row => row.id === "experimental");
  const forced = () => dialog()?.rows?.find(row => row.id === "forced");
  const insets = () => props.screen.viewport?.insets;
  return (
    <View
      class={`min-h-0 flex-1 items-center bg-scrim ${props.screen.viewport?.phone ? "justify-end" : "justify-center"}`}
      style={{
        paddingTop: 12 + (insets()?.top ?? 0),
        paddingRight: 12 + (insets()?.right ?? 0),
        paddingBottom: 12 + (insets()?.bottom ?? 0),
        paddingLeft: 12 + (insets()?.left ?? 0),
      }}
    >
      <View
        role="dialog"
        testID="dialog:experimental-driver"
        accessibilityLabel={dialog()?.title}
        class={`min-h-0 w-full shrink ${props.screen.viewport?.phone ? "" : "max-w-[496px]"}`}
      >
        <View class="relative min-h-0 shrink gap-2.5 rounded-(--radius-panel) bg-card px-5 py-[18px]">
          <View class="pointer-events-none absolute inset-0 rounded-(--radius-panel) border border-border" importantForAccessibility="no" />
          <Scroll class="min-h-0 shrink" contentClass="gap-2.5" scrollbar={false}>
            <View class="gap-0.5">
              <KitText variant="label" class="text-warning">{experimental()?.label}</KitText>
              <KitText variant="title" role="heading">{dialog()?.title}</KitText>
            </View>
            <KitText>{experimental()?.description}</KitText>
            <If when={forced()}><KitText variant="hint" class="text-warning">{forced()?.label}</KitText></If>
          </Scroll>
          <View class="min-h-1" />
          <View class="shrink-0 flex-row justify-end gap-2.5">
            <Each of={dialog()?.actions ?? []} key={action => action.id}>
              {action => <DetailButton action={action()} commands={props.commands} placement="dialog" />}
            </Each>
          </View>
        </View>
      </View>
    </View>
  );
}
