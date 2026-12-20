"""Исполняем предикат Room над SQLite, в том числе со старыми частично скрытыми строками."""
from pathlib import Path
import sqlite3, re
base=Path(__file__).resolve().parents[2]
src=(base/'app/src/main/java/ru/bruce/dispatcherinbox/data/InboxDao.kt').read_text()
predicate=src.split('val RECEIPT = """')[1].split('"""')[0]
db=sqlite3.connect(':memory:')
db.executescript('''create table inbox_items (id text primary key, status text, syncedAt integer, remoteId text, text text, archivedAt integer);
create table inbox_attachments (id text primary key, itemId text);
create table drive_checkpoints (key text primary key, remoteId text);''')
def seed(id,status='synced',at=100,parts=('text',),missing=None,mismatch=False,foreign=False,old=None):
    account='a@test/'
    proof='remote-'+id
    db.execute('insert into inbox_items values(?,?,?,?,?,?)',(id,status,at,proof,'hi' if 'text' in parts else None,old))
    if len(parts)>1:
        db.execute('insert into drive_checkpoints values(?,?)',(account+'event/'+id,proof))
    for k in parts:
        part='text' if k=='text' else id+'-'+k
        if k!='text': db.execute('insert into inbox_attachments values(?,?)',(part,id))
        if k!=missing:
            db.execute('insert into drive_checkpoints values(?,?)',(('other/' if k=='b' and foreign else account)+'item/'+id+'/'+part, (proof if len(parts)==1 and not mismatch else 'r-'+part)))
seed('text');seed('file',parts=('a',));seed('group',parts=('a','b','text'));seed('new',at=101)
seed('missing',parts=('a','b','text'),missing='b',old=2);seed('wrong',parts=('a',),mismatch=True)
seed('cross',parts=('a','b'),foreign=True);seed('empty',parts=());seed('undated',at=None)
for st in ['queued','syncing','error','draft']:seed(st,status=st)
ok=lambda: set(x[0] for x in db.execute('select i.id from inbox_items i where '+predicate))
assert ok()=={'text','file','group','new'}
update='update inbox_items set archivedAt=900 where archivedAt is null and id in (select i.id from inbox_items i where '+predicate+')'
db.execute(update+' and syncedAt <= 100')
assert set(x[0] for x in db.execute('select id from inbox_items where archivedAt=900'))=={'file','text','group'}
assert db.execute(update+" and id in ('new','empty','missing','queued')").rowcount==1
assert db.execute(update).rowcount==0
assert db.execute('select count(*) from inbox_items').fetchone()[0]==13 and 'missing' not in ok()
print('SQL: 13 сочетаний состояний; срок включительно, ручная очистка, повтор и сохранность строк: OK')
