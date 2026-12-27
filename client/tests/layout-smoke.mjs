import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { once } from 'node:events';
import { setTimeout as delay } from 'node:timers/promises';

const base = process.env.DTA_TEST_URL ?? 'http://127.0.0.1:4200';
const browserPath = process.env.DTA_TEST_BROWSER;
assert(browserPath, 'Set DTA_TEST_BROWSER to a Chromium-based browser executable.');
const header = 'Full thread dump OpenJDK 64-Bit Server VM (synthetic test sample):';
const blockedThread = `"blocked-worker" #1 prio=5
   java.lang.Thread.State: BLOCKED (on object monitor)
        at example.Worker.run(Worker.java:12)
        - waiting to lock <0x42> (a java.lang.Object)`;
const runnableThread = id => `"worker-${id}" #${id} prio=5
   java.lang.Thread.State: RUNNABLE
        at example.Worker.run(Worker.java:20)`;
const profile = await mkdtemp(join(tmpdir(), 'dta-layout-'));
const browser = spawn(browserPath, [
  '--headless', '--no-first-run', '--disable-background-networking', '--remote-debugging-port=0',
  '--user-data-dir=' + profile, 'about:blank',
], { stdio: 'ignore' });
let ws;
try {
  await once(browser, 'spawn');
  let port;
  for (let tries = 0; tries < 100 && !port; tries++) {
    const file = await readFile(join(profile, 'DevToolsActivePort'), 'utf8').catch(() => '');
    port = file.split('\n')[0];
    if (!port) await delay(100);
  }
  assert(port, 'Browser did not open a debugging port.');
  const pages = await fetch('http://127.0.0.1:' + port + '/json/list').then(r => r.json());
  ws = new WebSocket(pages.find(page => page.type === 'page').webSocketDebuggerUrl);
  await once(ws, 'open');
  let id = 0;
  const cdp = (method, params = {}) => new Promise((resolve, reject) => {
    const requestId = ++id;
    function listener(event) {
      const result = JSON.parse(event.data);
      if (result.id !== requestId) return;
      ws.removeEventListener('message', listener);
      if (result.error) reject(new Error(result.error.message));
      else resolve(result.result);
    }
    ws.addEventListener('message', listener);
    ws.send(JSON.stringify({ id: requestId, method, params }));
  });
  const evaluate = async expression => {
    const result = await cdp('Runtime.evaluate', { expression, returnByValue: true });
    if (result.exceptionDetails) throw new Error(JSON.stringify(result.exceptionDetails));
    return result.result.value;
  };
  const form = new FormData();
  form.append('dumps', new Blob([[header, blockedThread, runnableThread(2)].join('\n\n')]), 'dump1.txt');
  const upload = await fetch(base + '/api/analyses', { method: 'POST', body: form });
  if (!upload.ok) throw new Error('Upload failed: ' + upload.status + ' ' + await upload.text());
  const { analysisId } = await upload.json();
  const results = [];
  const until = async expression => {
    for (let i = 0; i < 80; i++) {
      if (await evaluate(expression)) return;
      await delay(50);
    }
    throw new Error(expression);
  };
  for (const [page, path, selector] of [
    ['Upload', '/', '.upload-panel'],
    ['Report', '/reports/' + analysisId, '.thread-row'],
  ]) {
    await cdp('Page.navigate', { url: base + path });
    for (let tries = 0; tries < 100; tries++) {
      if (await evaluate('location.href === ' + JSON.stringify(base + path) + ' && !!document.querySelector(' + JSON.stringify(selector) + ')')) break;
      if (tries === 99) throw new Error(page + ' did not render');
      await delay(100);
    }
    let closed;
    if (page === 'Upload') {
      for (const width of [1440, 720]) {
        await cdp('Emulation.setDeviceMetricsOverride', { width, height: 900, deviceScaleFactor: 1, mobile: false });
        assert(await evaluate(`(() => {
          const panel = document.querySelector('.upload-panel').getBoundingClientRect();
          const tip = document.querySelector('.tip').getBoundingClientRect();
          return panel.left === tip.left && panel.right === tip.right && panel.bottom < tip.top;
        })()`), 'Upload tip alignment');
      }
    }
    if (page === 'Report') {
      assert(await evaluate(`document.querySelector('.threads-pagination').innerText.trim() === 'Page 1 of 1' && !document.querySelector('.threads-pagination button')`), 'Single-page label and controls');
      for (let i = 0; i < 2; i++) {
        await evaluate(`document.querySelector('.filters [aria-haspopup="dialog"]').click()`);
        assert(await evaluate(`document.activeElement.id === 'state-filter-title' && getComputedStyle(document.activeElement).outlineStyle === 'none'`), 'Dialog initial focus');
        await cdp('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Tab' });
        await cdp('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Tab' });
        assert(await evaluate(`document.activeElement.matches('input[type=checkbox]') && getComputedStyle(document.activeElement).outlineStyle !== 'none'`), 'Keyboard focus ring');
        await evaluate(`document.querySelector('.state-filter').close()`);
      }
      const icon = await evaluate(`(() => {
        const icon = document.querySelector('.capture-info-icon');
        icon.scrollIntoView({ block: 'center' });
        const bounds = icon.getBoundingClientRect();
        return { x: bounds.x + bounds.width / 2, y: bounds.y + bounds.height / 2 };
      })()`);
      await cdp('Input.dispatchMouseEvent', { type: 'mouseMoved', ...icon });
      await until(`getComputedStyle(document.querySelector('.capture-info-content')).visibility === 'visible'
        && document.querySelector('.capture-info-content ul').children.length > 0`);
      await cdp('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 1, y: 1 });
      await until(`getComputedStyle(document.querySelector('.capture-info-content')).visibility === 'hidden'`);
      closed = await evaluate(`getComputedStyle(document.querySelector('.thread-row .disclosure-marker')).transform`);
      await evaluate(`document.querySelector('.prompt-preview').click()`);
      await until(`!!document.querySelector('.prompt-box textarea')`);
      await evaluate(`document.querySelector('.prompt-preview').click()`);
      await evaluate('document.querySelector(".thread-row").click()');
      for (let tries = 0; tries < 100; tries++) {
        if (await evaluate('!!document.querySelector(".thread-detail pre")')) break;
        if (tries === 99) throw new Error('Expanded thread detail did not render');
        await delay(100);
      }
    }
    if (page === 'Report') {
      assert(await evaluate(`document.querySelector('.thread-row').getAttribute('aria-expanded') === 'true' && getComputedStyle(document.querySelector('.thread-row .disclosure-marker')).transform !== ${JSON.stringify(closed)}`), 'Chevron opens');
      await evaluate("document.querySelectorAll('.thread-row')[1].click()");
      await until("document.querySelectorAll('.thread-detail pre').length === 2");
      await evaluate("document.querySelectorAll('.thread-row')[1].click()");
      assert(await evaluate("document.querySelectorAll('.thread-detail pre').length === 1 && document.querySelector('.thread-row').getAttribute('aria-expanded') === 'true'"),
        'Closing one detail leaves the other open');
    }
    for (const [width, height] of [[1920,1080],[1440,900],[960,1080],[720,900],[520,800],[390,844],[320,640],[280,640]]) {
      await cdp('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false });
      const layout = await evaluate(`(() => {
        const mark = document.querySelector('.brand-mark').getBoundingClientRect();
        const shell = document.querySelector('.topbar-inner');
        const viewport = document.documentElement.clientWidth;
        return {
          viewport, iconLeft: Math.round(mark.left * 10) / 10,
          gutter: parseFloat(getComputedStyle(shell).paddingLeft),
          overflow: Math.max(document.documentElement.scrollWidth, document.body.scrollWidth) - viewport,
        };
      })()`);
      results.push({ page, width, height, ...layout });
    }
  }
  const many = new FormData();
  const manyThreads = Array.from({ length: 16 }, (_, index) => runnableThread(index + 1).replace('RUNNABLE', 'BLOCKED'));
  manyThreads[14] = manyThreads[14].replace('worker-15', '');
  manyThreads[15] = manyThreads[15].replace('worker-16', '');
  const deadlockFooter = 'Found one Java-level deadlock:\nFound 1 deadlock.';
  many.append('dumps', new Blob([[header, ...manyThreads, deadlockFooter].join('\n\n')]), 'many.txt');
  const response = await fetch(base + '/api/analyses', { method: 'POST', body: many });
  assert(response.ok, 'Multi-page sample uploaded');
  const multiPath = base + '/reports/' + (await response.json()).analysisId;
  await cdp('Page.navigate', { url: multiPath });
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 1 of 4'
    && document.querySelectorAll('.per-capture-findings .finding-card').length === 5`);
  assert(await evaluate("document.querySelector('.findings-page-size select').value === '5'"), 'Default is 5 findings per page');
  const setFindingsPageSize = size => evaluate(`(() => {
    const select = document.querySelector('.findings-page-size select');
    select.value = ${JSON.stringify(size)};
    select.dispatchEvent(new Event('change', { bubbles: true }));
  })()`);
  await setFindingsPageSize('25');
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 1 of 1'
    && !document.querySelector('.findings-pagination button') && !!document.querySelector('.findings-page-size select')`);
  await setFindingsPageSize('10');
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 1 of 2'`);
  assert(await evaluate(`document.querySelectorAll('.per-capture-findings .finding-card').length === 10
    && document.querySelector('.findings-pagination button:first-of-type').disabled
    && !!document.querySelector('.finding-card.deadlock')`), 'First findings page and separate top finding');
  await evaluate(`document.querySelector('.findings-pagination button:last-child').click()`);
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 2 of 2'
    && document.querySelectorAll('.per-capture-findings .finding-card').length === 6
    && document.querySelector('.findings-pagination button:last-child').disabled`);
  assert(await evaluate("document.activeElement.matches('.findings-heading')"), 'Page navigation returns focus to the findings heading');
  await until(`document.querySelector('.threads-pagination span')?.textContent.trim() === 'Page 1 of 2'`);
  await evaluate(`[...document.querySelectorAll('.per-capture-findings .thread-name-link')]
    .find(link => link.textContent.trim() === 'Unknown thread (assigned: blocked thread-2)').click()`);
  await until(`document.querySelector('.threads-pagination span')?.textContent.trim() === 'Page 2 of 2'
    && document.activeElement.dataset.threadId === '1-16'
    && document.querySelector('[data-thread-id="1-16"][aria-expanded="true"] + .thread-detail pre')?.textContent.includes('Worker.java:20')`);
  assert(await evaluate(`(() => {
    const stack = document.querySelector('[data-thread-id="1-16"] + .thread-detail pre').getBoundingClientRect();
    return stack.top >= 0 && stack.top < innerHeight;
  })()`), 'The expanded stack is visible after following the thread link');
  assert(await evaluate(`document.querySelector('[data-thread-id="1-16"]').textContent
    .includes('Unknown thread (assigned: blocked thread-2)')`), 'Finding and thread list share the assigned name');
  await evaluate(`document.querySelector('.threads-pagination button:first-child').click()`);
  await evaluate(`document.querySelector('.findings-pagination button:first-of-type').click()`);
  await until(`document.querySelectorAll('.per-capture-findings .finding-card').length === 10`);
  await until(`document.querySelector('.threads-pagination span')?.textContent.trim() === 'Page 1 of 2'`);
  await evaluate(`document.querySelector('.threads-pagination button:last-child').click()`);
  await until(`document.querySelector('.threads-pagination span')?.textContent.trim() === 'Page 2 of 2' && document.querySelector('.threads-pagination button:last-child').disabled`);
  await evaluate(`document.querySelector('.report-expiry .add-dumps-trigger').click()`);
  await until(`document.querySelector('.add-dumps-dialog').open && location.href === ${JSON.stringify(multiPath)}`);
  await evaluate(`document.querySelector('.add-dumps-dialog .upload-actions button[type="button"]').click()`);
  await until(`!document.querySelector('.add-dumps-dialog').open && !document.querySelector('.add-dumps-dialog app-upload-screen') && location.href === ${JSON.stringify(multiPath)}`);
  const selectFollowUp = threadId => `(() => {
    const picker = document.querySelector('input[type=file]');
    const selection = new DataTransfer();
    selection.items.add(new File([${JSON.stringify([header, runnableThread(threadId)].join('\n\n'))}], 'follow-up.txt'));
    picker.files = selection.files;
    picker.dispatchEvent(new Event('change', { bubbles: true }));
  })()`;
  for (const alreadyUsed of [1, 2, 3]) {
    await evaluate(`document.querySelector('.report-expiry .add-dumps-trigger').click()`);
    const remaining = 4 - alreadyUsed;
    const capacity = `Up to ${remaining} ${remaining === 1 ? 'file' : 'files'} ·`;
    await until(`document.querySelector('.add-dumps-dialog .dropzone .muted')?.textContent.trim().startsWith(${JSON.stringify(capacity)})`);
    const selected = `0 of ${remaining} ${remaining === 1 ? 'file' : 'files'} selected`;
    assert(await evaluate(`document.querySelector('.add-dumps-dialog .form-footer .muted')?.textContent.trim() === ${JSON.stringify(selected)}`),
      'Selection counter uses the remaining slots');
    await evaluate(selectFollowUp(90 + alreadyUsed));
    await evaluate(`document.querySelector('.add-dumps-dialog .form-footer button').click()`);
    await until(`!document.querySelector('.add-dumps-dialog').open && location.href === ${JSON.stringify(multiPath)} && document.querySelector('.captures')?.children.length === ${alreadyUsed + 1}`);
  }
  await evaluate(`document.querySelector('.report-expiry .add-dumps-trigger').click()`);
  await until(`document.querySelector('.add-dumps-dialog [role=status]')?.textContent.includes('This analysis is full') && !document.querySelector('.add-dumps-dialog input[type=file]')`);
  await cdp('Page.navigate', { url: base + '/' });
  await until(`!![...document.querySelectorAll('.upload-heading button')].find(button => button.textContent.trim() === 'Try Sample Analysis')`);
  await evaluate(`document.querySelector('.upload-heading button').click()`);
  await until(`location.pathname.startsWith('/reports/')
    && document.querySelector('.finding-card.deadlock h3')?.textContent.trim() === 'Monitor Deadlock'
    && document.querySelector('.top-findings + .recurring-waits .finding-card')?.textContent.includes('2 of 2 analyzed captures')`);
  await evaluate("document.querySelector('.recurring-waits .dump-evidence summary').click()");
  await until(`(() => {
    const evidence = document.querySelector('.recurring-waits .dump-evidence');
    return evidence.open && evidence.textContent.includes('Dump 1 · Waiting thread')
      && evidence.textContent.includes('Dump 2 · Monitor owner')
      && [...evidence.querySelectorAll('.dump-evidence-line .muted')].every(label => label.textContent.startsWith('Line '))
      && evidence.textContent.includes('- locked <0x42>');
  })()`);
  await evaluate("document.querySelector('.recurring-waits .dump-evidence summary').click()");
  await cdp('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
  assert(await evaluate(`[...document.querySelectorAll('.findings-header')].every(header => {
    const title = header.querySelector('h2').getBoundingClientRect();
    const filters = header.querySelector('.findings-filters').getBoundingClientRect();
    return title.right <= filters.left && Math.abs(title.top + title.height / 2 - filters.top - filters.height / 2) < 1
      && Math.abs(filters.right - header.getBoundingClientRect().right) < 1;
  })`), 'Each findings filter is aligned to the right of its heading');
  await cdp('Emulation.setDeviceMetricsOverride', { width: 280, height: 640, deviceScaleFactor: 1, mobile: false });
  assert(await evaluate(`document.documentElement.scrollWidth === document.documentElement.clientWidth
    && [...document.querySelectorAll('.findings-header')].every(header =>
      header.querySelector('h2').getBoundingClientRect().bottom <= header.querySelector('.findings-filters').getBoundingClientRect().top)`), 'Findings filters fit narrow screens without horizontal scrolling');
  await cdp('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
  assert(await evaluate(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 1 of 2'
    && document.querySelectorAll('.per-capture-findings .finding-card').length === 5`), 'Sample has five findings on the first page');
  await evaluate(`document.querySelector('.findings-pagination button:last-child').click()`);
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 2 of 2'
    && document.querySelectorAll('.per-capture-findings .finding-card').length === 1`);
  await evaluate(`document.querySelector('.finding-card.deadlock .prompt-preview').click()`);
  await until(`(() => {
    const prompt = document.querySelector('.finding-card.deadlock textarea')?.value ?? '';
    return prompt.includes('example/SampleWorker.java:23') && prompt.includes('> 23 |')
      && prompt.includes('Selected dump excerpts (locations refer to the uploaded dump)')
      && prompt.includes('synchronized (secondLock)') && prompt.includes('consistent acquisition order')
      && !document.querySelector('.finding-card.deadlock .finding-source');
  })()`);
  await evaluate(`document.querySelector('.finding-card.deadlock .source-preview').click()`);
  await until(`document.querySelectorAll('.finding-card.deadlock .matched-source-line').length === 2
    && document.querySelector('.finding-card.deadlock .finding-source')?.textContent.includes('consistent acquisition order')`);
  assert(await evaluate(`[...document.querySelectorAll('.source-code')].every(block => {
    const lines = [...block.querySelectorAll('.source-line')].map(line => line.getBoundingClientRect());
    return lines.every((line, index) => index === 0 || Math.abs(line.top - lines[index - 1].bottom) < 1);
  })`), 'Source preview keeps adjacent lines close together');
  await evaluate(`(() => {
    const textarea = document.querySelector('.finding-card.deadlock textarea');
    textarea.value += '\\nUser note for investigation.';
    textarea.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await evaluate("document.querySelector('.combine-prompts-trigger').click()");
  await until(`document.querySelector('.combine-toolbar button[aria-haspopup=dialog]').disabled
    && document.querySelectorAll('.finding-checkbox').length === 3`);
  await evaluate("document.querySelector('.finding-card.deadlock .finding-checkbox').click()");
  await evaluate("document.querySelector('.per-capture-findings .finding-checkbox').click()");
  await evaluate("document.querySelector('.findings-pagination button:first-of-type').click()");
  await until(`document.querySelector('.findings-page-label').textContent.trim() === 'Page 1 of 2'
    && document.querySelector('.combine-toolbar [role=status]').textContent.includes('2 selected')`);
  await evaluate(`(() => {
    const search = document.querySelector('.recurring-waits input[type=search]');
    search.value = 'no-matching-wait';
    search.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await until(`!document.querySelector('.recurring-waits .finding-card')
    && document.querySelector('.finding-card.deadlock .finding-checkbox').checked
    && document.querySelectorAll('.per-capture-findings .finding-checkbox').length === 5
    && document.querySelector('.combine-toolbar [role=status]').textContent.includes('2 selected')`);
  await evaluate(`(() => {
    const search = document.querySelector('.top-findings .findings-filters input');
    search.value = 'MONITOR dump 1';
    search.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await until(`document.querySelector('.top-findings .findings-match-count')?.textContent.includes('1 of ')
    && document.querySelector('.finding-card.deadlock .finding-checkbox').checked`);
  await evaluate(`(() => {
    const search = document.querySelector('.per-capture-findings .findings-filters input');
    search.value = 'no-matching-thread';
    search.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await until(`document.querySelector('.per-capture-findings').textContent.includes('No per-capture findings match your search.')
    && document.querySelector('.finding-card.deadlock .finding-checkbox').checked
    && document.querySelector('.top-findings .select-all-matches').textContent.trim() === 'Unselect All'
    && document.querySelector('.per-capture-findings .select-all-matches').disabled`);
  await evaluate(`(() => {
    const search = document.querySelector('.top-findings input');
    const waits = document.querySelector('.recurring-waits input[type=search]');
    search.value = '';
    search.dispatchEvent(new Event('input', { bubbles: true }));
    waits.value = '';
    waits.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await until(`document.querySelector('.recurring-waits .finding-card') && !document.querySelector('.per-capture-findings .finding-checkbox')`);
  await evaluate(`(() => {
    const search = document.querySelector('.per-capture-findings .findings-filters input');
    search.value = '';
    search.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 1 of 2'
    && document.querySelector('.combine-toolbar [role=status]').textContent.includes('2 selected')`);
  await evaluate("document.querySelector('.combine-toolbar button[aria-haspopup=dialog]').click()");
  await until(`(() => {
    const prompt = document.querySelector('#combined-prompt-text')?.value ?? '';
    return prompt.includes('prioritized investigation and verification plan')
      && prompt.includes('## Finding 1') && prompt.includes('## Finding 2') && !prompt.includes('## Finding 3')
      && prompt.includes('User note for investigation.') && prompt.includes('sample-queued-worker-31')
      && prompt.includes('example/SampleWorker.java:16');
  })()`);
  await cdp('Browser.grantPermissions', { origin: base, permissions: ['clipboardReadWrite', 'clipboardSanitizedWrite'] });
  const copyButton = await evaluate(`(() => {
    const button = document.querySelector('.combined-prompt-dialog .prompt-footer button');
    button.scrollIntoView({ block: 'nearest' });
    const bounds = button.getBoundingClientRect();
    return { x: bounds.x + bounds.width / 2, y: bounds.y + bounds.height / 2 };
  })()`);
  await cdp('Input.dispatchMouseEvent', { type: 'mousePressed', button: 'left', clickCount: 1, ...copyButton });
  await cdp('Input.dispatchMouseEvent', { type: 'mouseReleased', button: 'left', clickCount: 1, ...copyButton });
  await until(`document.querySelector('.combined-prompt-dialog .prompt-footer [role=status]').textContent.includes('Combined prompt copied.')`);
  await evaluate("document.querySelector('.combined-prompt-dialog .dialog-header button').click()");
  await evaluate("document.querySelector('.combine-toolbar .text-button').click()");
  await until("!document.querySelector('.finding-checkbox')");
  await evaluate(`(() => {
    const search = document.querySelector('.per-capture-findings input[type=search]');
    search.value = 'blocked';
    search.dispatchEvent(new Event('input', { bubbles: true }));
    document.querySelector('.combine-prompts-trigger').click();
  })()`);
  await until(`!document.querySelector('.per-capture-findings .select-all-matches')?.disabled && !document.querySelector('.recurring-waits .select-all-matches').disabled`);
  await evaluate("document.querySelector('.recurring-waits .select-all-matches').click()");
  await until("document.querySelector('.recurring-waits .finding-checkbox')?.checked && !document.querySelector('.finding-card.deadlock .finding-checkbox').checked");
  await evaluate("document.querySelector('.combine-toolbar button[aria-haspopup=dialog]').click()");
  await until(`document.querySelector('.combined-prompt-dialog textarea')?.value.includes('Recurring Monitor Wait')
    && document.querySelector('.combined-prompt-dialog textarea')?.value.includes('Observed waiting to acquire in dumps: 1, 2')
    && document.querySelector('.combined-prompt-dialog textarea')?.value.includes('Dump 2 · Monitor owner')`);
  await evaluate("document.querySelector('.combined-prompt-dialog .dialog-header button').click()");
  await evaluate("document.querySelector('.recurring-waits .select-all-matches').click()");
  await until("document.querySelector('.recurring-waits .finding-checkbox')?.checked === false");
  await evaluate("document.querySelector('.per-capture-findings .select-all-matches').click()");
  await until(`document.querySelector('.combine-toolbar [role=status]').textContent.includes('6 selected')
    && document.querySelectorAll('.per-capture-findings .finding-checkbox:checked').length === 5
    && document.querySelector('.per-capture-findings .select-all-matches').textContent.trim() === 'Unselect All'`);
  await evaluate("document.querySelector('.findings-pagination button:last-child').click()");
  await until(`document.querySelector('.findings-page-label')?.textContent.trim() === 'Page 2 of 2'
    && document.querySelector('.per-capture-findings .finding-checkbox')?.checked`);
  await evaluate("document.querySelector('.per-capture-findings .select-all-matches').click()");
  await until(`document.querySelector('.combine-toolbar [role=status]').textContent.includes('0 selected')
    && !document.querySelector('.per-capture-findings .finding-checkbox')?.checked
    && document.querySelector('.per-capture-findings .select-all-matches').textContent.trim() === 'Select All'`);
  await until(`document.querySelector('.finding-card.deadlock .finding-checkbox')?.checked === false`);
  await evaluate("document.querySelector('.combine-toolbar .text-button').click()");
  await until("!document.querySelector('.finding-checkbox')");
  await evaluate(`(() => {
    const preview = document.querySelector('.finding-card.deadlock .prompt-preview');
    if (preview.getAttribute('aria-expanded') === 'false') preview.click();
  })()`);
  await until("document.querySelector('.finding-card.deadlock textarea')?.value.includes('User note for investigation.')");
  await evaluate(`if (!document.querySelector('.source-origin')) document.querySelector('.finding-card.deadlock .source-preview').click()`);
  await until("document.querySelector('.source-origin')?.textContent.includes('Bundled Sample Source')");
  await evaluate(`[...document.querySelectorAll('.report-actions button')].find(button => button.textContent.trim() === 'Connect Repositories').click()`);
  await until(`document.querySelector('.source-dialog').open`);
  await evaluate(`document.querySelector('.source-form-header button').click()`);
  assert(await evaluate(`(() => {
    const dialog = document.querySelector('.source-dialog');
    const [repository, commit, root] = dialog.querySelectorAll('input');
    return dialog.open && repository.value === 'apache/commons-lang' && /^[a-f0-9]{40}$/.test(commit.value)
      && root.value === 'src/main/java' && document.querySelector('.source-origin').textContent.includes('Bundled Sample Source');
  })()`), 'Sample values fill the form without changing the active repository');
  await evaluate("document.querySelector('.source-form-actions .secondary').click()");
  await until("document.querySelectorAll('.repository-fields').length === 2");
  await evaluate(`(() => {
    const inputs = document.querySelectorAll('.repository-fields')[1].querySelectorAll('input');
    ['example/service', 'b'.repeat(40), 'service/src/main/java'].forEach((value, index) => {
      inputs[index].value = value;
      inputs[index].dispatchEvent(new Event('input', { bubbles: true }));
    });
  })()`);
  await evaluate(`document.querySelector('.source-form button[type=submit]').click()`);
  await until(`!document.querySelector('.source-dialog').open
    && [...document.querySelectorAll('.intro [role=status]')].some(status =>
      status.textContent.includes('apache/commons-lang') && status.textContent.includes('example/service')
      && status.textContent.includes('View Source'))`);
  assert(await evaluate(`document.querySelector('.finding-card.deadlock textarea').value.includes('User note for investigation.')
    && document.querySelector('.finding-card.deadlock .prompt-footer').textContent.includes('Refresh Prompt')`),
    'Changing the repository preserves prompt edits until the user refreshes');
  const sidebarAction = label => evaluate(`
    [...document.querySelectorAll('.sidebar-nav a, .sidebar-nav button')]
      .find(action => action.textContent.trim() === ${JSON.stringify(label)}).click()`);
  const openSidebar = () => evaluate(`document.querySelector('.brand-mark').click()`);
  const selectTheme = theme => evaluate(`document.querySelector('.theme-options input[value=${theme}]').click()`);
  await cdp('Emulation.setDeviceMetricsOverride', { width: 280, height: 640, deviceScaleFactor: 1, mobile: false });
  await openSidebar();
  await sidebarAction('Thread Dump Guide');
  await until(`document.activeElement.id === 'sidebar-title' && document.activeElement.textContent === 'Thread Dump Guide'`);
  assert(await evaluate(`(() => {
    const sidebar = document.querySelector('.app-sidebar');
    return sidebar.scrollWidth === sidebar.clientWidth && sidebar.textContent.includes('Thread.dump_to_file -format=json');
  })()`), 'Guide fits the narrow drawer and includes the JSON capture command');
  await evaluate(`document.querySelector('.sidebar-back').click()`);
  await sidebarAction('Settings');
  const prefer = value => cdp('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value }] });
  const panelColor = () => evaluate(`getComputedStyle(document.querySelector('.report-layout .panel')).backgroundColor`);
  await prefer('light');
  const lightPanel = await panelColor();
  await prefer('dark');
  const darkPanel = await panelColor();
  assert.notEqual(darkPanel, lightPanel, 'System default follows device appearance');
  await selectTheme('dark');
  await prefer('light');
  assert.equal(await panelColor(), darkPanel, 'Dark overrides the device preference');
  await selectTheme('light');
  assert.equal(await panelColor(), lightPanel, 'Light restores the light palette');
  await selectTheme('dark');
  await cdp('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await cdp('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await until(`!document.querySelector('.app-sidebar').open && document.activeElement.matches('.brand-mark')`);
  assert(await evaluate(`document.querySelector('.finding-card.deadlock textarea').value.includes('User note for investigation.')`),
    'Using the sidebar preserves the active report and its draft');
  await cdp('Page.reload', { ignoreCache: true });
  await until(`!!document.querySelector('.report-layout .panel') && document.documentElement.dataset.theme === 'dark'`);
  assert.equal(await panelColor(), darkPanel, 'The selected theme survives reload');
  assert(await evaluate(`[...document.querySelectorAll('link[rel="stylesheet"]')]
    .some(link => link.sheet && matchMedia(link.media || 'all').matches)`), 'A stylesheet is active after hard refresh');
  const originalReport = await evaluate('location.pathname');
  await openSidebar();
  await sidebarAction('Try Sample Analysis');
  await until(`location.pathname.startsWith('/reports/') && location.pathname !== ${JSON.stringify(originalReport)}
    && !document.querySelector('.app-sidebar').open && !!document.querySelector('.finding-card.deadlock')`);
  const sampleAnalysisId = await evaluate(`location.pathname.split('/').at(-1)`);
  await evaluate(`[...document.querySelectorAll('.per-capture-findings .thread-name-link')]
    .find(link => link.textContent.trim() === 'Unknown thread (assigned: blocked thread-1)').click()`);
  await until(`document.querySelector('.thread-row[aria-expanded="true"]')?.textContent
    .includes('Unknown thread (assigned: blocked thread-1)')
    && document.querySelector('.thread-detail pre')?.textContent.includes('SampleWorker.useLock')`);
  await evaluate(`document.querySelector('.finding-card.deadlock .source-preview').click()`);
  await until(`document.querySelector('.source-origin')?.textContent.includes('Bundled Sample Source')`);
  await openSidebar();
  await sidebarAction('New Analysis');
  await until(`location.pathname === '/' && !!document.querySelector('.upload-panel') && !document.querySelector('.app-sidebar').open`);

  await cdp('Fetch.enable', { patterns: [{ urlPattern: base + '/api/analyses' }] });
  const sampleRequest = new Promise(resolve => {
    function onPaused(event) {
      const message = JSON.parse(event.data);
      if (message.method !== 'Fetch.requestPaused') return;
      ws.removeEventListener('message', onPaused);
      resolve(message.params.requestId);
    }
    ws.addEventListener('message', onPaused);
  });
  await openSidebar();
  await sidebarAction('Try Sample Analysis');
  await until(`document.querySelector('.sidebar-nav button:disabled')?.textContent.includes('Analyzing Sample')`);
  await sidebarAction('New Analysis');
  await until(`location.pathname === '/' && !document.querySelector('.app-sidebar').open`);
  await cdp('Fetch.fulfillRequest', {
    requestId: await sampleRequest,
    responseCode: 200,
    responseHeaders: [{ name: 'Content-Type', value: 'application/json' }],
    body: Buffer.from(JSON.stringify({ analysisId: sampleAnalysisId })).toString('base64'),
  });
  await cdp('Fetch.disable');
  await until(`document.querySelector('.sidebar-nav button')?.textContent.trim() === 'Try Sample Analysis'`);
  assert.equal(await evaluate('location.pathname'), '/', 'New Analysis on the upload page supersedes a pending sample redirect');

  console.log('Passed sidebar navigation, keyboard focus, narrow layout, theme switching and persistence checks.');
  console.log('Passed dialog focus and keyboard indicator, thread chevron, prompt preview, pagination and tip alignment checks.');
  console.table(results);
  if (results.some(({ width, viewport, iconLeft, gutter, overflow }) =>
    width !== viewport || Math.abs(iconLeft - gutter) > .1 || overflow !== 0)) process.exitCode = 1;
} finally {
  ws?.close();
  if (browser.pid && browser.exitCode === null && browser.signalCode === null) {
    const stopped = once(browser, 'exit');
    browser.kill();
    await stopped;
  }
  await rm(profile, { recursive: true, force: true });
}
