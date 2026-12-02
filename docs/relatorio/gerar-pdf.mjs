// Gera docs/relatorio-fase-3.pdf a partir de relatorio-fase-3.html, preenchendo as URLs do Cloud Run.
//
//   node docs/relatorio/gerar-pdf.mjs <id-do-projeto> <numero-do-projeto> [regiao]
//
// O Cloud Run dá a cada serviço a URL https://<servico>-<numero-do-projeto>.<regiao>.run.app
// (o número aparece em `gcloud projects describe <id> --format "value(projectNumber)"`).
// Sem argumentos, as URLs saem como modelo a preencher. Precisa do Edge ou do Chrome instalado
// (ou do caminho de um deles em NAVEGADOR).
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const pasta = path.dirname(fileURLToPath(import.meta.url));
const [projeto = '<projeto>', numero = '<nº do projeto>', regiao = 'southamerica-east1'] = process.argv.slice(2);

const escapar = (texto) => texto.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const url = (servico) => escapar(`https://${servico}-${numero}.${regiao}.run.app`);
const valores = {
  URL_FRONTEND: url('frontend'),
  URL_GATEWAY: url('api-gateway'),
  URL_USUARIOS: url('usuarios-service'),
  URL_INGRESSOS: url('ingressos-service'),
  URL_PEDIDOS: url('pedidos-service'),
  CONEXAO_SQL: escapar(`${projeto}:${regiao}:ticket-wizard-db`),
};

let html = fs.readFileSync(path.join(pasta, 'relatorio-fase-3.html'), 'utf8');
html = html.replace(/\{\{(\w+)\}\}/g, (marca, nome) => valores[nome] ?? marca);

const temporario = path.join(os.tmpdir(), 'relatorio-fase-3-preenchido.html');
fs.writeFileSync(temporario, html);

const navegadores = [
  process.env.NAVEGADOR,
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
];
const navegador = navegadores.find((caminho) => caminho && fs.existsSync(caminho));
if (!navegador) {
  console.error('Edge ou Chrome não encontrado.');
  process.exit(1);
}

const saida = path.resolve(pasta, '..', 'relatorio-fase-3.pdf');
execFileSync(navegador, ['--headless', '--disable-gpu', '--no-pdf-header-footer',
  `--print-to-pdf=${saida}`, pathToFileURL(temporario).href], { stdio: 'inherit' });
fs.rmSync(temporario);
console.log(`PDF gerado: ${saida}`);
