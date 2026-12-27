"""Xulan MySQL 8 + local store snapshot. Use a protected, encrypted destination outside the application."""
import argparse
from datetime import datetime,date
from decimal import Decimal
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sys
from tempfile import TemporaryDirectory
import pymysql
from storage_audit import database_from_environment,link,OBJECT

# Session secrets must not become usable again. The new scheduler will claim unfinished work.
EPHEMERAL={"session_token","work_lease"}
NAME=re.compile(r"[a-zA-Z0-9_]+")
DIGEST=re.compile(r"[0-9a-f]{64}")


def require(condition):
    if not condition:raise ValueError("Incomplete or unsupported backup")


def identifier(value):
    require(NAME.fullmatch(value))
    return "`"+value+"`"


def literal(value):
    # Emit text as hex. SQL modes, quoted text, NUL, multiline data and mysql client commands cannot alter the dump.
    if value is None:return "NULL"
    if isinstance(value,(int,Decimal)):return str(value)
    if isinstance(value,(datetime,date)):return "'"+str(value)+"'"
    if isinstance(value,bytes):return "X'"+value.hex()+"'"
    if isinstance(value,str):return "CONVERT(X'"+value.encode("utf8").hex()+"' USING utf8mb4)"
    raise ValueError("Unsupported database field")


def write_database(cursor,path):
    db=cursor.connection
    cursor.execute("""SELECT table_name AS t,engine AS engine FROM information_schema.tables
                      WHERE table_schema=DATABASE() ORDER BY table_name""")
    catalog=cursor.fetchall()
    tables=[row["t"] for row in catalog]
    require(all(row["engine"]=="InnoDB" for row in catalog))
    require({"tenant","flyway_schema_history","blob_object","receipt","access_grant"}<=set(tables))
    cursor.execute("SELECT COUNT(*) n FROM information_schema.triggers WHERE trigger_schema=DATABASE()")
    require(cursor.fetchone()["n"]==0)
    cursor.execute("""SELECT COUNT(*) n FROM information_schema.columns
                    WHERE table_schema=DATABASE() AND generation_expression<>''""")
    require(cursor.fetchone()["n"]==0)
    cursor.execute("SELECT MAX(CAST(version AS UNSIGNED)) n FROM flyway_schema_history WHERE success=1")
    version=int(cursor.fetchone()["n"])
    cursor.execute("SELECT location,size,sha256 FROM blob_object ORDER BY id")
    objects=list(cursor.fetchall())
    counts={}
    with path.open("x",encoding="utf8",newline="\n") as stream:
        stream.write("SET NAMES utf8mb4;\nSET time_zone = '+00:00';\nSET SESSION sql_mode='STRICT_ALL_TABLES,NO_AUTO_VALUE_ON_ZERO';\n")
        stream.write("SET SESSION foreign_key_checks=0;\n")
        for name in tables:
            table=identifier(name)
            cursor.execute("SHOW CREATE TABLE "+table)
            ddl=cursor.fetchone()["Create Table"]
            require(ddl.startswith("CREATE TABLE "+table+" ("))
            stream.write(ddl+";\n")
        for name in tables:
            counts[name]=0
            if name in EPHEMERAL:continue
            table=identifier(name)
            with db.cursor(pymysql.cursors.SSCursor) as rows:
                rows.execute("SELECT * FROM "+table)
                columns=",".join(identifier(column[0]) for column in rows.description)
                prefix="INSERT INTO "+table+" ("+columns+") VALUES ("
                for row in rows:
                    stream.write(prefix+",".join(map(literal,row))+");\n")
                    counts[name]+=1
        stream.write("SET SESSION foreign_key_checks=1;\n")
    require(len(objects)==counts["blob_object"])
    return version,counts,objects


def file_digest(path):
    require(path.is_file() and not link(path))
    with path.open("rb") as handle:
        return hashlib.file_digest(handle,"sha256").hexdigest()


def object_path(folder,record):
    key=record["location"]
    require(OBJECT.fullmatch(key) and DIGEST.fullmatch(record["sha256"]) and record["size"]>=0)
    path=folder/"objects"/key[:2]/key
    require(not any(link(p) for p in (folder,folder/"objects",path.parent,path)))
    require(path.resolve().is_relative_to(folder.resolve()))
    return path


def verify(destination):
    manifest=destination/"manifest.json"
    require(destination.is_dir() and not link(destination) and manifest.is_file() and not link(manifest))
    result=json.loads(manifest.read_text("utf8"))
    require(result["format"]==1 and file_digest(destination/"database.sql")==result["sqlSha256"])
    files=destination/"files"
    require(not link(files) and (files/"stage").is_dir() and (files/"objects").is_dir())
    expected=set()
    for item in result["objects"]:
        path=object_path(files,item)
        require(path not in expected and path.stat().st_size==item["size"] and file_digest(path)==item["sha256"])
        expected.add(path)
    require(len(expected)==result["tables"]["blob_object"])
    for location,folders,entries in os.walk(destination,followlinks=False):
        base=Path(location)
        for name in folders:require(not link(base/name))
        for name in entries:require(base/name in expected or base/name in (manifest,destination/"database.sql"))
    return result


def create(cursor,source,destination):
    source=Path(source).absolute()
    destination=Path(destination).absolute()
    require(source.is_dir() and (source/"objects").is_dir() and not link(source) and not link(source/"objects"))
    require(destination.parent.is_dir() and not destination.exists() and not link(destination))
    require(not destination.resolve().is_relative_to(source.resolve()))
    with TemporaryDirectory(dir=destination.parent,prefix=".xulan-copy-") as folder:
        work=Path(folder)/"private"
        work.mkdir(mode=0o700)
        sql=work/"database.sql"
        cursor.execute("SET SESSION time_zone='+00:00'")
        cursor.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        cursor.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
        try:
            cursor.execute("SELECT UTC_TIMESTAMP(3) captured")
            at=cursor.fetchone()["captured"].isoformat()+"Z"
            version,counts,objects=write_database(cursor,sql)
        finally:
            cursor.connection.rollback()
        # Bound objects are immutable. A concurrently discarded unbound object makes this attempt fail closed.
        files=work/"files"
        (files/"objects").mkdir(parents=True)
        (files/"stage").mkdir()
        for item in objects:
            src=object_path(source,item)
            dst=object_path(files,item)
            require(src.is_file() and src.stat().st_size==item["size"])
            dst.parent.mkdir(exist_ok=True)
            shutil.copyfile(src,dst)
        result=dict(format=1,schema=version,snapshotUtc=at,tables=counts,objects=objects,sqlSha256=file_digest(sql))
        (work/"manifest.json").write_text(json.dumps(result,indent=2),encoding="utf8")
        verify(work)
        require(not destination.exists() and not link(destination))
        work.rename(destination)
        return result


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action",choices=["create","verify"])
    parser.add_argument("destination",type=Path)
    args=parser.parse_args()
    try:
        if args.action=="verify":result=verify(args.destination)
        else:
            with database_from_environment() as db,db.cursor() as cursor:
                result=create(cursor,Path(os.environ["FILE_ROOT"]),args.destination)
        print(json.dumps({"schema":result["schema"],"snapshotUtc":result["snapshotUtc"],
            "tables":len(result["tables"]),"objects":len(result["objects"]),
            "manifestSha256":file_digest(args.destination/"manifest.json")}))
        return 0
    except (OSError,KeyError,ValueError,TypeError,pymysql.Error) as exc:
        print("备份未完成或校验失败。请核对专用连接、文件、剩余空间及目标目录。",type(exc).__name__,file=sys.stderr)
        return 2


if __name__=="__main__":
    sys.exit(main())
