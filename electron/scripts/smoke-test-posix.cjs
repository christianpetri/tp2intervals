const { spawn } = require('node:child_process');
const fs = require('node:fs/promises');
const net = require('node:net');
const path = require('node:path');

const port = 44864;
const unavailableProviderPort = 44989;
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

async function unusedPort() {
  const server = net.createServer();
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  const result = server.address().port;
  await new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve()));
  return result;
}

async function ensurePortFree(portNumber) {
  const server = net.createServer();
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(portNumber, '127.0.0.1', resolve);
  });
  await new Promise((resolve, reject) => server.close(error => error ? reject(error) : resolve()));
}

async function findMainLogs(directory) {
  const entries = await fs.readdir(directory, { withFileTypes: true });
  const nested = await Promise.all(entries.map(async entry => {
    const fullPath = path.join(directory, entry.name);
    if (entry.isDirectory()) return findMainLogs(fullPath);
    return entry.isFile() && entry.name === 'main.log' ? [fullPath] : [];
  }));
  return nested.flat();
}

async function inspectRenderer(webSocketUrl) {
  const socket = new WebSocket(webSocketUrl);
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      socket.close();
      reject(new Error('Renderer inspection timed out'));
    }, 15000);
    socket.addEventListener('open', () => socket.send(JSON.stringify({
      id: 1,
      method: 'Runtime.evaluate',
      params: {
        expression: `(async () => ({
          title: document.title,
          textLength: document.body.innerText.trim().length,
          platform: window.electron?.appPlatform,
          bridge: typeof window.electron?.bootHealthy,
          apiStatus: (await fetch('http://localhost:44864/api/configuration')).status
        }))()`,
        awaitPromise: true,
        returnByValue: true,
      },
    })));
    socket.addEventListener('message', event => {
      const response = JSON.parse(event.data);
      if (response.id !== 1) return;
      clearTimeout(timer);
      socket.close();
      const value = response.result?.result?.value;
      if (response.error || response.result?.exceptionDetails ||
          value?.title !== 'tp2intervals' || !value.textLength ||
          value.platform !== process.platform || value.bridge !== 'boolean' || value.apiStatus !== 200) {
        reject(new Error(`Renderer check failed: ${JSON.stringify(response)}`));
      } else {
        resolve();
      }
    });
    socket.addEventListener('error', () => {
      clearTimeout(timer);
      reject(new Error('Cannot connect to renderer debugger'));
    });
  });
}

async function smokeTest(executable, label) {
  await ensurePortFree(port);
  await ensurePortFree(unavailableProviderPort);
  const data = await fs.mkdtemp(path.join(process.env.RUNNER_TEMP, 'tp2intervals-smoke-'));
  let debugPort;
  do {
    debugPort = await unusedPort();
  } while (debugPort === port || debugPort === unavailableProviderPort);
  const env = {
    ...process.env,
    HOME: data,
    XDG_CACHE_HOME: path.join(data, '.cache'),
    XDG_CONFIG_HOME: path.join(data, '.config'),
    APP_INTERVALS_API_URL: `http://127.0.0.1:${unavailableProviderPort}`,
    APP_TRAINING_PEAKS_API_URL: `http://127.0.0.1:${unavailableProviderPort}`,
    APP_TRAINER_ROAD_API_URL: `http://127.0.0.1:${unavailableProviderPort}`,
    NO_PROXY: 'localhost,127.0.0.1',
  };
  delete env.SERVER_PORT;
  delete env.SERVER_ADDRESS;
  const args = [`--user-data-dir=${data}`, '--remote-debugging-address=127.0.0.1', `--remote-debugging-port=${debugPort}`];
  if (process.platform === 'linux') args.push('--no-sandbox', '--disable-dev-shm-usage');
  const child = spawn(executable, args, { cwd: data, env, detached: true, stdio: 'ignore' });
  let spawnError;
  child.once('error', error => { spawnError = error; });
  try {
    let ready = false;
    for (let i = 0; i < 240; i++) {
      if (spawnError) throw spawnError;
      if (child.exitCode !== null || child.signalCode !== null) {
        throw new Error(`${label} exited early: ${child.exitCode ?? child.signalCode}`);
      }
      const health = await fetch(`http://127.0.0.1:${port}/actuator/health`)
        .then(response => response.ok ? response.json() : null)
        .catch(() => null);
      if (health?.status === 'UP') {
        ready = true;
        break;
      }
      await delay(1000);
    }
    if (!ready) throw new Error(`${label} did not become ready in time`);
    await fs.access(path.join(data, 'tp2intervals.sqlite'));
    let page;
    for (let i = 0; i < 60; i++) {
      const pages = await fetch(`http://127.0.0.1:${debugPort}/json`)
        .then(response => response.json())
        .catch(() => []);
      page = pages.find(item => item.type === 'page' &&
        /\/browser\/(?:index\.html)?#\/config(?:[/?].*)?$/.test(item.url) && item.title === 'tp2intervals');
      if (page) break;
      await delay(1000);
    }
    if (!page) throw new Error(`${label} renderer did not load`);
    await inspectRenderer(page.webSocketDebuggerUrl);
    console.log(`${label}: isolated database, backend, renderer and preload bridge passed`);
  } catch (error) {
    const logs = await findMainLogs(data);
    for (const log of logs) {
      const text = await fs.readFile(log, 'utf8');
      console.error(`--- ${log} ---\n${text.split('\n').slice(-40).join('\n')}`);
    }
    throw error;
  } finally {
    if (child.pid) {
      try {
        process.kill(-child.pid, 'SIGTERM');
      } catch (error) {
        if (error.code !== 'ESRCH') throw error;
      }
      await Promise.race([new Promise(resolve => child.once('exit', resolve)), delay(10000)]);
      try {
        process.kill(-child.pid, 'SIGKILL');
      } catch (error) {
        if (error.code !== 'ESRCH') throw error;
      }
    }
  }
}

async function main() {
  if (!process.env.RUNNER_TEMP) throw new Error('RUNNER_TEMP must point to an isolated temporary directory');
  const dist = path.resolve('electron', 'dist');
  if (process.platform === 'linux') {
    await smokeTest(path.join(dist, 'linux-unpacked', 'tp2intervals'), 'Linux x64');
  } else if (process.platform === 'darwin') {
    const directory = process.arch === 'arm64' ? 'mac-arm64' : 'mac';
    const label = process.arch === 'arm64' ? 'macOS arm64' : 'macOS x64';
    await smokeTest(path.join(dist, directory, 'tp2intervals.app', 'Contents', 'MacOS', 'tp2intervals'), label);
  } else {
    throw new Error(`Unsupported platform: ${process.platform}`);
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
