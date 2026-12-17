import { context } from "nsh";

export const GamepadStatus = context<(() => string | undefined) | undefined>(undefined);
