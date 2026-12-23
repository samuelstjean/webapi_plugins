/**
 * Opens the WebAPI Data Access download page (served by this Jupyter server at
 * data-access/) in a drawer that slides in over JupyterLab, from a launcher
 * tile, the File menu or the command palette. The page talks to this
 * extension by postMessage (same origin only) to:
 *   - close the drawer (Escape inside the page),
 *   - learn the open notebook and its language (to pick the code tab),
 *   - insert the notebook line into that notebook,
 *   - report a started download, followed in the status bar.
 * Closing the drawer only hides it: the page, and a download, keep going.
 */

import { JupyterFrontEnd, JupyterFrontEndPlugin } from '@jupyterlab/application';
import { ICommandPalette } from '@jupyterlab/apputils';
import { PageConfig, URLExt } from '@jupyterlab/coreutils';
import { ILauncher } from '@jupyterlab/launcher';
import { IMainMenu } from '@jupyterlab/mainmenu';
import { INotebookTracker, NotebookActions, NotebookPanel } from '@jupyterlab/notebook';
import { ServerConnection } from '@jupyterlab/services';
import { IStatusBar } from '@jupyterlab/statusbar';
import { ITranslator, nullTranslator } from '@jupyterlab/translation';
import { LabIcon } from '@jupyterlab/ui-components';
import { Widget } from '@lumino/widgets';

const COMMAND = 'data-access-ui:open';
const SOURCE = 'data-access-ui'; // marks this extension's messages, both ways
const PAGE = 'data-access/';

const TEXTS = {
  en: {
    title: 'Download OMOP data',
    caption: 'Download OMOP data from WebAPI into files your notebooks can read',
    category: 'Data',
    close: 'Close',
    running: 'OMOP download {percent}',
    preparing: 'OMOP download…',
    done: 'OMOP data ready',
    failed: 'OMOP download failed',
    statusTitle: 'Open the OMOP download panel'
  },
  fr: {
    title: 'Télécharger des données OMOP',
    caption: 'Télécharger des données OMOP de WebAPI dans des fichiers lisibles par vos notebooks',
    category: 'Données',
    close: 'Fermer',
    running: 'Téléchargement OMOP {percent}',
    preparing: 'Téléchargement OMOP…',
    done: 'Données OMOP prêtes',
    failed: 'Échec du téléchargement OMOP',
    statusTitle: 'Ouvrir le panneau de téléchargement OMOP'
  }
};
type Texts = (typeof TEXTS)['en'];

const icon = new LabIcon({
  name: 'data-access-ui:icon',
  svgstr:
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">' +
    '<path fill="#0b6e6e" d="M5 3h14a2 2 0 0 1 2 2v6h-2V5H5v14h6v2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zm2 4h10v2H7zm0 4h6v2H7zm0 4h3v2H7z"/>' +
    '<path fill="#1f4e8c" d="M16 12h2v6.17l1.59-1.58L21 18l-4 4-4-4 1.41-1.41L16 18.17z"/></svg>'
});

/** The drawer: a backdrop and a panel holding the page in an iframe, built on first use. */
class Drawer {
  private root: HTMLDivElement | null = null;
  private frame: HTMLIFrameElement | null = null;
  private panel: HTMLElement | null = null;
  private returnFocus: HTMLElement | null = null;
  isOpen = false;

  constructor(private texts: Texts) {}

  get frameWindow(): Window | null {
    return this.frame?.contentWindow ?? null;
  }

  open(): void {
    if (!this.root) {
      this.build();
    }
    if (this.isOpen) {
      return;
    }
    const active = document.activeElement;
    this.returnFocus = active instanceof HTMLElement ? active : null;
    this.isOpen = true;
    this.root!.classList.add('data-access-open');
    this.root!.setAttribute('aria-hidden', 'false');
    window.setTimeout(() => this.frame?.focus(), 260);
  }

  close(restoreFocus = true): void {
    if (!this.isOpen || !this.root) {
      return;
    }
    this.isOpen = false;
    this.root.classList.remove('data-access-open');
    this.root.setAttribute('aria-hidden', 'true');
    if (restoreFocus) {
      this.returnFocus?.focus();
    }
  }

  toggle(): void {
    this.isOpen ? this.close() : this.open();
  }

  private build(): void {
    const root = document.createElement('div');
    root.className = 'data-access-drawer';
    root.setAttribute('aria-hidden', 'true');

    const backdrop = document.createElement('div');
    backdrop.className = 'data-access-drawer-backdrop';
    backdrop.addEventListener('click', () => this.close());

    const panel = document.createElement('aside');
    panel.className = 'data-access-drawer-panel';
    panel.setAttribute('role', 'dialog');
    panel.setAttribute('aria-modal', 'true');
    panel.setAttribute('aria-label', this.texts.title);
    panel.tabIndex = -1;

    const head = document.createElement('div');
    head.className = 'data-access-drawer-head';
    const title = document.createElement('h2');
    title.textContent = this.texts.title;
    const close = document.createElement('button');
    close.className = 'data-access-drawer-close';
    close.type = 'button';
    close.title = this.texts.close;
    close.setAttribute('aria-label', this.texts.close);
    close.textContent = '×';
    close.addEventListener('click', () => this.close());
    head.append(title, close);

    const frame = document.createElement('iframe');
    frame.className = 'data-access-drawer-frame';
    frame.title = this.texts.title;
    frame.src = URLExt.join(PageConfig.getBaseUrl(), PAGE) + '?embed=1';

    panel.append(head, frame);
    root.append(backdrop, panel);
    document.body.append(root);
    // Capture phase, so Escape closes the drawer before JupyterLab's shortcuts see it.
    document.addEventListener('keydown', this.onKey, true);

    this.root = root;
    this.panel = panel;
    this.frame = frame;
  }

  private onKey = (event: KeyboardEvent): void => {
    if (this.isOpen && event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      this.close();
    } else if (this.isOpen && event.key === 'Tab' && this.panel && !this.panel.contains(document.activeElement)) {
      // Keep keyboard focus inside the drawer while it is open.
      event.preventDefault();
      this.frame?.focus();
    }
  };
}

/** The status bar item: shown while a download runs, and after it ends until clicked. */
class StatusItem extends Widget {
  constructor(
    private texts: Texts,
    onClick: () => void
  ) {
    super();
    this.addClass('data-access-status');
    this.node.title = texts.statusTitle;
    this.node.setAttribute('role', 'button');
    this.node.tabIndex = 0;
    this.node.addEventListener('click', onClick);
    this.node.addEventListener('keydown', event => {
      if (event.key === 'Enter' || event.key === ' ') {
        event.preventDefault();
        onClick();
      }
    });
    this.hide();
  }

  setStatus(status: string, progress: number | null): void {
    this.removeClass('data-access-done');
    this.removeClass('data-access-failed');
    if (status === 'running') {
      this.node.textContent =
        progress === null
          ? '⬇ ' + this.texts.preparing
          : '⬇ ' + this.texts.running.replace('{percent}', `${Math.floor(progress * 100)} %`);
    } else if (status === 'done') {
      this.node.textContent = '✓ ' + this.texts.done;
      this.addClass('data-access-done');
    } else if (status === 'failed') {
      this.node.textContent = '✗ ' + this.texts.failed;
      this.addClass('data-access-failed');
    } else {
      this.hide();
      return;
    }
    this.show();
  }
}

const plugin: JupyterFrontEndPlugin<void> = {
  id: 'data-access-ui:plugin',
  description: 'Open the WebAPI Data Access download page in a drawer, and follow downloads in the status bar.',
  autoStart: true,
  optional: [ILauncher, ICommandPalette, IMainMenu, INotebookTracker, IStatusBar, ITranslator],
  activate: (
    app: JupyterFrontEnd,
    launcher: ILauncher | null,
    palette: ICommandPalette | null,
    mainMenu: IMainMenu | null,
    notebooks: INotebookTracker | null,
    statusBar: IStatusBar | null,
    translator: ITranslator | null
  ) => {
    const languageCode = (translator?.languageCode ?? document.documentElement.lang ?? 'en').toLowerCase();
    const locale = languageCode.startsWith('fr') ? 'fr' : 'en';
    const texts = TEXTS[locale];
    const drawer = new Drawer(texts);
    const settings = app.serviceManager.serverSettings;

    const post = (message: Record<string, unknown>): void => {
      drawer.frameWindow?.postMessage({ source: SOURCE, ...message }, window.location.origin);
    };

    // ------------------------------------------------------------ the open notebook

    const notebookLanguage = (panel: NotebookPanel | null): string | null => {
      if (!panel?.model) {
        return null;
      }
      const info = panel.model.getMetadata('language_info') as { name?: string } | undefined;
      const spec = panel.model.getMetadata('kernelspec') as { language?: string; name?: string } | undefined;
      let language = info?.name ?? spec?.language;
      if (!language) {
        const kernel = panel.sessionContext.session?.kernel?.name ?? spec?.name;
        language = kernel ? app.serviceManager.kernelspecs.specs?.kernelspecs[kernel]?.language : undefined;
      }
      return language ? language.toLowerCase() : null;
    };

    const sendContext = (): void => {
      const panel = notebooks?.currentWidget ?? null;
      post({
        type: 'context',
        locale,
        notebook: panel ? panel.title.label : null,
        language: notebookLanguage(panel)
      });
    };
    notebooks?.currentChanged.connect(sendContext);

    const insert = (code: string): void => {
      const panel = notebooks?.currentWidget ?? null;
      if (!panel) {
        post({ type: 'insert-result', ok: false });
        return;
      }
      const notebook = panel.content;
      const active = notebook.activeCell;
      // Fill an empty code cell where the user is, else add a cell below it.
      if (!(active && active.model.type === 'code' && active.model.sharedModel.getSource().trim() === '')) {
        NotebookActions.insertBelow(notebook);
      }
      notebook.activeCell?.model.sharedModel.setSource(code);
      drawer.close(false);
      app.shell.activateById(panel.id);
      notebook.mode = 'edit';
      // Shift+Enter then runs the line. Again once the drawer has slid out:
      // Notebook 7 moves the focus while it activates the notebook.
      const focusEditor = (): void => notebook.activeCell?.editor?.focus();
      focusEditor();
      window.setTimeout(focusEditor, 300);
      post({ type: 'insert-result', ok: true, notebook: panel.title.label });
    };

    // ------------------------------------------------------------ downloads in the status bar

    const status = new StatusItem(texts, () => {
      if (status.hasClass('data-access-done') || status.hasClass('data-access-failed')) {
        status.setStatus('', null); // a finished download: seen once the drawer opens
      }
      drawer.open();
      sendContext();
    });
    let watching: string | null = null;

    const getJson = async (path: string): Promise<any> => {
      const response = await ServerConnection.makeRequest(URLExt.join(settings.baseUrl, PAGE, path), {}, settings);
      if (!response.ok) {
        throw new Error(`${response.status}`);
      }
      return response.json();
    };

    const watch = async (jobId: string): Promise<void> => {
      if (watching === jobId) {
        return;
      }
      watching = jobId;
      let failures = 0;
      while (watching === jobId) {
        try {
          // since: far past the end, so the log lines are not sent again
          const job = await getJson(`api/jobs/${jobId}?since=1000000000`);
          failures = 0;
          status.setStatus(job.status, job.progress);
          if (job.status !== 'running') {
            if (job.status === 'cancelled') {
              status.setStatus('', null);
            }
            break;
          }
        } catch {
          if (++failures > 5) {
            status.setStatus('', null);
            break;
          }
        }
        await new Promise(resolve => window.setTimeout(resolve, 1500));
      }
      if (watching === jobId) {
        watching = null;
      }
    };

    if (statusBar) {
      statusBar.registerStatusItem('data-access-ui:status', { item: status, align: 'left', rank: 900 });
      // A download started before JupyterLab was (re)loaded.
      getJson('api/state')
        .then(state => state.job && watch(state.job))
        .catch(() => undefined); // the page's server extension may be off: stay quiet
    }

    // ------------------------------------------------------------ messages from the page

    window.addEventListener('message', (event: MessageEvent) => {
      if (event.origin !== window.location.origin || event.source !== drawer.frameWindow) {
        return;
      }
      const data = event.data;
      if (!data || data.source !== SOURCE) {
        return;
      }
      switch (data.type) {
        case 'ready':
          sendContext();
          break;
        case 'close':
          drawer.close();
          break;
        case 'job-started':
          if (typeof data.id === 'string' && statusBar) {
            void watch(data.id);
          }
          break;
        case 'insert':
          if (typeof data.code === 'string') {
            insert(data.code);
          }
          break;
      }
    });

    // ------------------------------------------------------------ ways in

    app.commands.addCommand(COMMAND, {
      label: texts.title,
      caption: texts.caption,
      icon: args => (args['isPalette'] ? undefined : icon),
      isToggled: () => drawer.isOpen,
      execute: () => {
        drawer.toggle();
        if (drawer.isOpen) {
          sendContext();
        }
      }
    });
    // In JupyterLab's own "Other" section, whose name is translated ("Autre" in French),
    // after its tiles so the section keeps its usual icon.
    const other = (translator ?? nullTranslator).load('jupyterlab').__('Other');
    launcher?.add({ command: COMMAND, category: other, rank: 100 });
    palette?.addItem({ command: COMMAND, category: texts.category });
    mainMenu?.fileMenu.addGroup([{ command: COMMAND }], 2);
  }
};

export default plugin;
