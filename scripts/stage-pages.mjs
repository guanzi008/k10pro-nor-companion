// SPDX-License-Identifier: MIT
// Give each deployment one immutable path for the entire module graph.
// Retain the old top-level files for previously cached HTML documents.
import { cp, readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const [directory, commit] = process.argv.slice(2);
if (!directory || !/^[a-f0-9]{40}$/.test(commit)) throw Error('Expected a Pages directory and commit SHA');
const root = resolve(directory);
const version = commit.slice(0, 16);
const assets = resolve(root, 'assets', version);
const html = await readFile(resolve(root, 'index.html'), 'utf8');
const entry = '  <link rel="stylesheet" href="./style.css">\n  <script type="module" src="./app.mjs"></script>';
if (!html.includes(entry)) throw Error('Missing workbench entry point');
for (const file of ['style.css', 'app.mjs', 'protocol', 'core', 'sim', 'vendor']) {
  await cp(resolve(root, file), resolve(assets, file), {recursive:true});
}
// An old HTML document may outlive the release it references on Pages.
// Resolve the release only at launch, never during a live radio session.
const bootstrap = `  <link rel="stylesheet" href="./assets/${version}/style.css" id="site-style">
  <script type="module">
    let version = '${version}';
    try {
      const result = await fetch('./version.txt?t=' + Date.now(), {
        cache: 'no-store', signal: AbortSignal.timeout(2500)
      });
      const latest = (await result.text()).trim();
      if (result.ok && /^[a-f0-9]{16}$/.test(latest)) version = latest;
    } catch { /* Use this document's build if the version check fails. */ }
    const path = new URL('./assets/' + version + '/', document.baseURI);
    const css = document.getElementById('site-style');
    const style = new URL('style.css', path).href;
    if (css.href !== style) css.href = style;
    try {
      await import(new URL('app.mjs', path));
      document.documentElement.dataset.build = version;
    }
    catch { document.getElementById('sim-status').textContent = '工作台加载失败，请刷新页面。'; }
  </script>`;
const page = html.replace(entry, bootstrap);
await writeFile(resolve(root, 'version.txt'), version + '\n');
await writeFile(resolve(root, 'index.html'), page);
await writeFile(resolve(root, 'ptt.html'), page);
