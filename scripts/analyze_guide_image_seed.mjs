// Flyway V2 덤프의 단일 행 INSERT 형식을 읽는 오프라인 조사 전용 도구.
import { readFileSync } from 'node:fs';

const sql = readFileSync(process.argv[2] ?? 'backend/src/main/resources/db/migration/V2__initial_seed.sql', 'utf8');
const tables = Object.fromEntries(['SAKE', 'BREWERY', 'BRAND'].map(name => [name, []]));
for (const line of sql.split(/\r?\n/)) {
  const insert = /^INSERT INTO \x60(SAKE|BREWERY|BRAND)\x60 \(([^)]+)\) VALUES (.*);$/.exec(line);
  if (!insert) continue;
  const [, table, columns, values] = insert;
  const keys = [...columns.matchAll(/\x60(\w+)\x60/g)].map(m => m[1]);
  // 문자열 내부 쉼표·괄호와 MySQL 이스케이프를 구분한다. 덤프 형식이 달라지면 실패한다.
  const tuple = /\(((?:'(?:\\.|''|[^'\\])*'|NULL|[-.\d]+|,)+)\)(?:,|$)/gy;
  const field = /('(?:\\.|''|[^'\\])*'|NULL|[-.\d]+)(?:,|$)/gy;
  while (tuple.lastIndex < values.length) {
    const offset = tuple.lastIndex;
    const row = tuple.exec(values);
    if (!row) throw new Error(table + ': unsupported tuple at ' + offset);
    const parsed = [];
    field.lastIndex = 0;
    while (field.lastIndex < row[1].length) {
      const match = field.exec(row[1]);
      if (!match) throw new Error(table + ': unsupported field');
      const val = match[1];
      parsed.push(val === 'NULL' ? null : val.startsWith("'") ?
        val.slice(1, -1).replace(/''|\\./g, v => v === "''" ? "'" :
          ({'0':'\0',b:'\b',n:'\n',r:'\r',t:'\t',Z:'\x1a'}[v[1]] ?? v[1])) : val);
    }
    if (parsed.length !== keys.length) throw new Error(table + ': wrong field count');
    tables[table].push(Object.fromEntries(keys.map((key, i) => [key, parsed[i]])));
  }
}
if (!tables.SAKE.length || !tables.BRAND.length || !tables.BREWERY.length) throw new Error('seed tables missing');
const catalogs = Object.fromEntries(['BREWERY', 'BRAND'].map(k => [k, new Map(tables[k].map(row => [row.no,row.name_ja]))]));
const rows = tables.SAKE.map(row => {
  const legacy = row.image_url;
  const filename = legacy?.split('/').at(-1) ?? null;
  const match = legacy?.match(/^https:\/\/sake-guide\.com\/images\/sake\/main\/big_([A-Za-z0-9_-]+\.[A-Za-z0-9]+)$/);
  return {
    no: Number(row.no), source_id: Number(row.source_id), name: row.name_ja,
    brewery: catalogs.BREWERY.get(row.brewery_no) ?? null, brand: catalogs.BRAND.get(row.brand_no) ?? null,
    type: row.sake_type, polishing: row.polishing_ratio, capacity: row.capacity_ml ?? null, variant: row.variant ?? null,
    legacy, filename, extension: filename?.split('.').at(-1)?.toLowerCase() ?? null,
    candidate: match && /^[1-9]\d*$/.test(row.source_id) ? 'https://sake-guide.com/img/w=400/products/' + row.source_id + '/' + match[1] : null,
  };
}).sort((a,b) => a.source_id - b.source_id || a.no - b.no);
const withUrl = rows.filter(row => row.legacy !== null);
const without = rows.filter(row => row.legacy === null);
const count = (items, key) => {
  const counts = new Map();
  for (const row of items) {
    const value = key(row);
    counts.set(value, (counts.get(value) ?? 0) + 1);
  }
  return [...counts];
};
const urlPart = (row, key) => {
  try { return new URL(row.legacy)[key]; } catch { return '(invalid)'; }
};
const duplicates = (items, key) => count(items, key).filter(([k,n]) => k !== null && n > 1);
const positions = (items, n) => Array.from({length:n},(_,i)=>items[Math.floor(i*(items.length-1)/(n-1))]).filter(Boolean);
const date = r => r.filename?.match(/^big_d(\d{8})/)?.[1] ?? '';
const dated = withUrl.filter(r => date(r)).toSorted((a,b)=>date(a).localeCompare(date(b)));
const byName = new Map();
for (const row of withUrl) {
  const k = [row.brewery,row.name.normalize('NFKC').replace(/\s+/g,' ').trim()].join('\t');
  if (!byName.has(k)) byName.set(k,[]);
  byName.get(k).push(row);
}
const sameName = [...byName.values()].find(group => group.length > 1)?.slice(0,2) ?? [];
const sample = new Map();
const mark = (group, reason) => {
  for (const row of group) {
    if (!sample.has(row.no)) sample.set(row.no,{...row, reasons:[]});
    sample.get(row.no).reasons.push(reason);
  }
};
mark([5681,6917,346].map(id=>withUrl.find(r=>r.source_id===id)).filter(Boolean),'user-confirmed');
mark(positions(withUrl,9),'source-id quantiles');
mark(positions(withUrl.filter(r=>r.extension==='png'),3),'PNG quantiles');
mark(positions(dated,3),'filename date strata');
mark(sameName,'same normalized name and brewery');
const report = {
  total: rows.length, withUrl: withUrl.length, withoutUrl: without.length,
  hosts: count(withUrl,r=>urlPart(r,'hostname')), paths: count(withUrl,r=>urlPart(r,'pathname').replace(/[^/]*$/,'')),
  bigPrefix: withUrl.filter(r=>r.filename?.startsWith('big_')).length, extensions: count(withUrl,r=>r.extension),
  viable: withUrl.filter(r=>r.candidate).length, unconvertible: withUrl.filter(r=>!r.candidate).length,
  duplicateFilename: duplicates(withUrl,r=>r.filename), duplicateSourceId: duplicates(rows,r=>r.source_id),
  duplicateCandidate: duplicates(withUrl,r=>r.candidate), imageSample: [...sample.values()], missingSample: positions(without,10),
};
console.log(JSON.stringify(process.argv.includes('--all') ? {...report, rows} : report, null, 2));
