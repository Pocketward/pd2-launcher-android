import type { Screen } from "../contract";
import type { Commands } from "../rows";
import type { Drafts, ScreenStore } from "../screen-store";

export interface SurfaceProps {
  screen: Screen;
  store: ScreenStore;
  commands: Commands;
  drafts: Drafts;
}
