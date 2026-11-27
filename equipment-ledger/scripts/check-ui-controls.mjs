import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';
import { parse } from '@vue/compiler-sfc';
import { baseParse } from '@vue/compiler-dom';
const root = fileURLToPath(new URL('../src/', import.meta.url));
const enumKeys = JSON.parse(await readFile(new URL('../src/i18n/enum-keys.json', import.meta.url), 'utf8'));
const labels = JSON.parse(await readFile(new URL('../src/i18n/zh-CN.json', import.meta.url), 'utf8'));
const registeredStatuses = new Set(
  Object.entries(enumKeys.status).flatMap(([code, key]) => [code, labels[key]]).filter(Boolean),
);
function hardcodedBusinessStatus(expression) {
  const comparisons = expression.matchAll(/\bstatus\s*[!=]==?\s*(tr\(\s*)?(['"])([^'"]+)\2/g);
  return [...comparisons].some(([, translated, , value]) =>
    registeredStatuses.has(translated ? labels[value] : value),
  );
}
assert.ok(hardcodedBusinessStatus("detail.canDispatch && order.status === '待派单'"));
assert.ok(hardcodedBusinessStatus("task.status === tr('ui.equipment.text0304')"));
assert.ok(!hardcodedBusinessStatus('order.status === RepairOrderStatus.PENDING_DISPATCH'));
const errors = [];
let files = 0;
async function scan(dir) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const file = resolve(dir, entry.name);
    if (entry.isDirectory()) {
      await scan(file);
      continue;
    }
    if (!file.endsWith('.vue')) continue;
    const template = parse(await readFile(file, 'utf8')).descriptor.template;
    if (!template) continue;
    files++;
    function walk(node) {
      if (
        node.type === 1 &&
        ['input', 'select', 'textarea', 'button', 'BusinessTableColumn'].includes(node.tag)
      )
        errors.push(
          `${file}:${node.loc.start.line}: use Element Plus or its shared business component instead of ${node.tag}`,
        );
      if (node.type === 1) {
        for (const prop of node.props) {
          if (prop.type === 7 && prop.exp && hardcodedBusinessStatus(prop.exp.content))
            errors.push(`${file}:${template.loc.start.line + prop.loc.start.line - 1}: use the business status enum in state comparisons`);
        }
      }
      for (const child of node.children || []) walk(child);
    }
    walk(baseParse(template.content));
  }
}
await scan(root);
if (errors.length) {
  console.error(errors.join('\n'));
  process.exitCode = 1;
} else
  console.log(
    `UI control checks passed: ${files} Vue components; no native control, obsolete column wrapper, or known status literal comparison violations.`,
  );
import assert from 'node:assert/strict';
