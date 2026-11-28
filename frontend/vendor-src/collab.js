// Everything the study room needs from npm, bundled into app/vendor/collab.js
// (npm run build:vendor). The app code itself stays unbundled.
export * as Y from "yjs";
export { WebsocketProvider } from "y-websocket";
export { yCollab, yUndoManagerKeymap } from "y-codemirror.next";
export { EditorView, basicSetup } from "codemirror";
export { EditorState, Compartment } from "@codemirror/state";
export { keymap } from "@codemirror/view";
export { indentWithTab } from "@codemirror/commands";
export { java } from "@codemirror/lang-java";
export { cpp } from "@codemirror/lang-cpp";
export { python } from "@codemirror/lang-python";
