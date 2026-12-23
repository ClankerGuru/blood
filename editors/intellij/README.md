# Blood for IntelliJ

Write Blood in IntelliJ and see a Blood UI view drawn beside it.

Runs on IntelliJ 2026.3 (build 263) or newer, with Blood installed on `PATH` or in `~/.blood/bin`. The plugin contains a library built for **Apple silicon Macs** only. Elsewhere it is untested: the tool window falls back to plain exit codes, and the preview has not been tried.

![A view and its preview after a click](docs/preview-clicked.png)

## What works

| Feature | Where it comes from | Proof |
| --- | --- | --- |
| Syntax colors, line comments, brackets | `editors/textmate`, copied into the plugin | [colors](docs/colors.png) |
| Errors with their message | `blood lsp` | [error](docs/error.png) |
| Hover, go to definition, folding | `blood lsp` | [hover](docs/hover.png) |
| Structure view | `blood lsp` | [structure](docs/structure.png) |
| **New Project > Blood**: an application, a library or a workspace with a first package | `blood new` | [dialog](docs/wizard.png), [the project](docs/wizard-made.png) |
| **New > Blood Package**, **Blood File**; **Tools > Blood > Initialize Blood Project** for a folder that has none | `blood new`, which never overwrites a file | [offer](docs/init-banner.png), [dialog](docs/init-dialog.png) |
| Run icons beside `fn main`, tests and `bench_*`, with Trace, Profile, Build and more in their menu; **Run** on files and folders | `blood run`, `test`, `bench`, `build`, `profile` | [gutter](docs/test-tree.png) |
| A test tree with rerun of failures and a way to the source. Blood reports no time per test, so the tree shows 0 ms | `blood test --json` | [tree](docs/test-tree.png) |
| **Blood** run configurations for `run`, `test`, `build`, `check`, `lint`, `bench`, `profile`, `map`, `show` and `load`, with a control for each option the installed Blood names in `--help-all` | `core/usage.blood` | [options](docs/run-options.png) |
| Places such as `main.blood:5:12` are links in the Run window | | |
| **Blood** tool window, **Code**: Check, Test, Run, Build, Lint, Stop; fixing lint findings after a look at them, dead code, maps, benchmarks, profiles. In a workspace you choose the package to run and build. Places in the output are links | `core/` reads the output, Compose draws it | [code](docs/tab-code.png), [an error](docs/panel-check.png), [a workspace](docs/workspace.png) |
| **Packages**: add with every option, update, lock, fetch, info, why, remove. A package that wants the network, files or C code is added after you allow it | `blood pkg`, `core/packages.blood` | [add](docs/packages-add.png), [allow](docs/packages-allow.png), [list](docs/packages.png) |
| **Toolchain**: updates, installed versions, a version for this project, the build cache, the daemon, restarting the language server | `blood update`, `toolchain`, `cache`, `daemon` | [toolchain](docs/tab-toolchain.png) |
| **Guide**: the manual of the installed Blood | `blood guide`, drawn by the IDE's Markdown renderer | [guide](docs/tab-guide-topic.png) |
| A **Blood** menu in the editor: source, docs, callers and derived code of the name at the caret. There and in the Project view: check, lint and outline of a file or folder | `blood show`, `check`, `lint`, `map` | [callers](docs/menu-callers.png) |
| **Blood Preview** tool window: the view, live | `preview/` and Compose | [drawn](docs/preview.png), [clicked](docs/preview-clicked.png), [saved](docs/preview-saved.png), [refused](docs/preview-error.png) |

## Preview

Open the **Blood Preview** tool window and a view file: one with `Model`, `Msg`, `fn draw(s: Model, mut v: ui.View<Msg>)` and `fn on(...)`, like `samples/shop/app/list.blood`. Click, scroll and type in it. Each save rebuilds the view and redraws it. If Blood refuses the file, its message appears above the last view that built.

- The first build downloads Blood's `ui` package, so it needs the network.
- The view is built with its whole package and the packages it depends on by path, from a copy in IntelliJ's system folder. Saving any of their files redraws it. The project itself is only read. See [a view using another file and package](docs/package.png) and [that other file changed](docs/package-other-file.png).
- A file outside any package, or in one whose path dependencies are missing, is built alone; the window says so.
- A rebuild goes on from the state the view had: see [a switch still on after an edit](docs/state-kept.png). When the `Model` has another shape it starts again from `Model {}` and [says so](docs/state-reset.png). The link **Start over** does the same at any time, for example to see a changed default.
- The state travels as JSON. A `Model` that holds a generic type of the project's own, or a library type without a JSON encoding, starts over on each save; the window says so.
- Boxes, borders, shadows, gradients, clips, text, lines, curves, arcs, triangles, icons and images are drawn: see [a view with a photo, icons and lines](docs/pictures.png) and [clicked](docs/pictures-clicked.png), from `samples/trail`. Glass is a flat fill, and squircles have plain round corners.
- SF Symbols and file icons are drawn by macOS itself. A symbol name macOS does not know draws nothing, as in an app.
- An app uploads its images to its window, which a preview does not have. A view names files for them with `pub fn preview_images() -> Vec<str>`, paths from the package's folder; the first is `ui.ImageId { raw: 1 }`. The window says how many images have no file. External texture slots are not drawn. A `Model` that holds a `ui.ImageId` starts over on each save, since that type has no JSON encoding.
- The view is always laid out in Blood's dark appearance.
- Each save frees the old view and the memory Blood kept for it, but the old library itself stays loaded until the IDE quits: macOS keeps a library with Objective-C classes, which Blood's `ui` package has, mapped after `dlclose`. In a test with eight copies of a small view that left about 0.4 MB for each, against 1.5 MB with nothing freed.

How it works: `preview/native_surface.blood` defines the native surface, a view that is laid out and stepped without a window. `preview/frame.blood` exports it, and `blood build --emit cdylib` compiles both into a copy of the view's package. Kotlin loads the library with `java.lang.foreign`, sends it events, reads the frame records and paints them on a Compose canvas. No browser is involved.

## Build and install

```sh
export JAVA_HOME="$HOME/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"   # Java 25
cd editors/intellij
./gradlew test buildPlugin
```

The build uses the IntelliJ in `~/Applications` when there is one (or `-PideaPath=.../Contents`) and otherwise downloads 2026.3.2; the download path is untested.

Install `build/distributions/blood-intellij-0.1.0.zip` with **Settings > Plugins > gear > Install Plugin from Disk**.

To try it without installing, `./gradlew runIde -PopenProject=DIR` opens a separate IntelliJ with its own settings.

The library calls need native access. IntelliJ 2026.3.2 starts with it enabled, so no warning appears.

## Layout

| Path | Purpose |
| --- | --- |
| `core/` | Blood: turns the output of a command into a headline and a first error, reads and edits dependencies and grants in manifests, prepares a manifest for the preview, and finds the types a view's state is made of |
| `preview/` | Blood: the native surface and its exports; `view.blood` is a sample view |
| `samples/` | Projects to try the preview with: `shop`, a small workspace, and `trail`, one with a photo, icons and lines |
| `src/main/` | Kotlin: processes, library calls, Compose and Jewel windows from the IDE's own copy |
| `src/demo/` | Drives a sandbox IDE and takes the screenshots in `docs/` |

```sh
(cd core && blood --db ../build/core-store test .)                       # the Blood tests
./gradlew runIde -PopenProject=DIR -PdemoOut=DIR -PdemoParts=error,panel  # screenshots
```
