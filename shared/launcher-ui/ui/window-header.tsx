import { platform, View } from "nsh";
import type { ViewProps } from "nsh";
import { TitleBar } from "nsh/base";

type WindowHeaderProps = Pick<ViewProps, "class" | "role" | "testID" | "children"> & {
  belowTitleBar?: boolean;
};

/** Gives an existing Linux header its window drag region and measured control insets. */
export function WindowHeader(props: WindowHeaderProps) {
  const row = (fill = false) => (
    <View
      class={fill ? `min-w-0 flex-1 ${props.class ?? ""}` : props.class}
      role={props.role}
      testID={props.testID}
    >
      {props.children}
    </View>
  );
  if (platform.os !== "linux") return row();
  return (
    <If when={!props.belowTitleBar} else={row()}>
      <TitleBar class="w-full">{row(true)}</TitleBar>
    </If>
  );
}
