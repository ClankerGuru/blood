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
| **Blood** tool window: Check, Test, Run, Stop | `core/` reads the output, Compose draws it | [check](docs/panel-check.png) |
| **Blood Preview** tool window: the view, live | `preview/` and Compose | [drawn](docs/preview.png), [clicked](docs/preview-clicked.png), [saved](docs/preview-saved.png), [refused](docs/preview-error.png) |

## Preview

Open the **Blood Preview** tool window and a view file: one with `Model`, `Msg`, `fn draw(s: Model, mut v: ui.View<Msg>)` and `fn on(...)`, like `samples/shop/app/list.blood`. Click, scroll and type in it. Each save rebuilds the view and redraws it. If Blood refuses the file, its message appears above the last view that built.

- The first build downloads Blood's `ui` package, so it needs the network.
- The view is built with its whole package and the packages it depends on by path, from a copy in IntelliJ's system folder. Saving any of their files redraws it. The project itself is only read. See [a view using another file and package](docs/package.png) and [that other file changed](docs/package-other-file.png).
- A file outside any package, or in one whose path dependencies are missing, is built alone; the window says so.
- A rebuild goes on from the state the view had: see [a switch still on after an edit](docs/state-kept.png). When the `Model` has another shape it starts again from `Model {}` and [says so](docs/state-reset.png). The link **Start over** does the same at any time, for example to see a changed default.
- The state travels as JSON. A `Model` that holds a generic type of the project's own, or a library type without a JSON encoding, starts over on each save; the window says so.
- Boxes, borders, shadows, gradients, clips and text are drawn. Icons, lines, triangles and images are not; the window says how many it left out. Glass is a flat fill, and squircles have plain round corners.
- The view is always laid out in Blood's dark appearance.
- The library of an earlier build stays in memory until the IDE quits (about 3 MB for each save), because Blood leaves a thread-exit hook that points into it.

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
| `core/` | Blood: turns the output of check, test and run into a headline and a first error, prepares a manifest for the preview, and finds the types a view's state is made of |
| `preview/` | Blood: the native surface and its exports; `view.blood` is a sample view |
| `samples/shop/` | A small workspace to try the preview with |
| `src/main/` | Kotlin: processes, library calls, Compose and Jewel windows from the IDE's own copy |
| `src/demo/` | Drives a sandbox IDE and takes the screenshots in `docs/` |

```sh
(cd core && blood --db ../build/core-store test .)                       # the Blood tests
./gradlew runIde -PopenProject=DIR -PdemoOut=DIR -PdemoParts=error,panel  # screenshots
```
