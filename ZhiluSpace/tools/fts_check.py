import sqlite3, re, unicodedata
# FTS5 查询逻辑离线验证脚本：用 Python 自带 sqlite3 复刻 FtsSchema 建表/触发器、CjkTokenizer 切分与 SearchDao 查询。
# 用法：python tools/fts_check.py
def is_cjk(ch):
    o=ord(ch); return 0x4E00<=o<=0x9FFF or 0x3400<=o<=0x4DBF or 0x3040<=o<=0x30FF or 0xAC00<=o<=0xD7AF
def segment(t):
    s=''.join(' '+c+' ' if is_cjk(c) else c for c in t)
    return re.sub(r'\s+',' ',s.strip())
def match(q):
    terms=[''.join(c for c in t if c.isalnum() or is_cjk(c)) for t in q.split()]
    terms=[t for t in terms if t]
    return ' '.join('"%s"'%segment(t).replace('"','""') if any(is_cjk(c) for c in t) else '"%s"*'%segment(t) for t in terms)
db=sqlite3.connect(':memory:')
print('sqlite', sqlite3.sqlite_version)
db.executescript('''
CREATE TABLE videos(id TEXT PRIMARY KEY, title TEXT);
CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, videoId TEXT, positionMs INTEGER, content TEXT);
CREATE VIRTUAL TABLE IF NOT EXISTS note_fts USING fts5(content, tokenize = 'unicode61');
CREATE TRIGGER IF NOT EXISTS notes_after_delete AFTER DELETE ON notes BEGIN
  DELETE FROM note_fts WHERE rowid = old.id;
END;
INSERT INTO videos VALUES('v1','二分查找 · 第1讲');
''')
for pos,c in [(1000,'二分查找的前提是数组有序'),(5000,'ExoPlayer 通过 CacheDataSource 边播边缓存'),(9000,'缓存淘汰用LRU'),(12000,'查找二叉树')]:
    cur=db.execute('INSERT INTO notes(videoId,positionMs,content) VALUES(?,?,?)',('v1',pos,c))
    db.execute('INSERT INTO note_fts(rowid, content) VALUES (?, ?)',(cur.lastrowid, segment(c)))
SQL='''SELECT n.id AS refId, n.videoId, n.positionMs, n.content AS text, COALESCE(v.title,'') AS videoTitle
FROM note_fts JOIN notes n ON n.id = note_fts.rowid LEFT JOIN videos v ON v.id = n.videoId
WHERE note_fts MATCH ? ORDER BY bm25(note_fts) ASC LIMIT 50'''
for q in ['二分','查找','缓存','exo','cachedata','lru','缓存 lru','分查','c++','a" OR( b','二查']:
    m=match(q); print(repr(q),'->',m,'=>',[(r[2],r[3]) for r in db.execute(SQL,(m,))])
db.execute('DELETE FROM notes WHERE id=1')
print('after delete fts rows:', db.execute('SELECT count(*) FROM note_fts').fetchone())
