"""Linux-only UGC rehearsal. Each run owns one local MySQL container and disposable files."""
import argparse
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
import re
import secrets
import selectors
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
from threading import Event
import struct
import zlib
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

from test_auth_integration import ROOT, interrupt, start_owned, stop_owned, wait_http

SCHEMAS = {kind: "sakezuki_ops_" + kind for kind in ("live", "restored", "v5")}
VIEWS = ("IMAGE_CURRENT_PUBLIC_GRANT", "IMAGE_DELIVERY_CANDIDATE", "PUBLIC_SAKE_IMAGE", "UGC_VERIFIED_STAGING",
         "CATALOG_MIGRATION_ASSET", "CATALOG_MIGRATION_OBJECT")
USER = "/api/user/sake-submissions"
ADMIN = "/api/admin/sake-submissions"
BASE = "http://127.0.0.1:8314"
RUNTIME_SCHEMA_VERSION = 33


def report(label, **fields):
    print(json.dumps({"event": label, **fields}, ensure_ascii=False), flush=True)


def expect(actual, expected, label):
    if actual != expected:
        raise RuntimeError(f"{label}: expected {expected!r}, got {actual!r}")


def stats(values):
    ordered = sorted(values)
    if not ordered:
        return {}
    return {name: round(ordered[min(len(ordered)-1, int((len(ordered)-1)*quantile))], 3)
            for name, quantile in (("p50", .50), ("p95", .95), ("p99", .99))}


def await_value(check, seconds, label):
    deadline = time.monotonic()+seconds
    while time.monotonic()<deadline:
        value = check()
        if value:
            return value
        time.sleep(.15)
    raise RuntimeError(f"Timed out waiting for {label}")


class Client:
    def __init__(self):
        self.http = urllib.request.build_opener(urllib.request.ProxyHandler({}),
                                              urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.token = None

    def request(self, path, *, method="GET", data=None, key=None, media="application/json", headers=None):
        req_headers = dict(headers or {})
        if self.token:
            req_headers["Authorization"] = "Bearer " + self.token
        if data is not None:
            req_headers["Content-Type"] = media
        if key:
            req_headers["Idempotency-Key"] = key
        if data is not None and not isinstance(data,bytes):
            data = json.dumps(data).encode()
        req = urllib.request.Request(BASE+path, data=data, headers=req_headers, method=method)
        try:
            result = self.http.open(req,timeout=10)
        except urllib.error.HTTPError as failure:
            result = failure
        with result:
            body = result.read()
            mime = result.headers.get("Content-Type","")
            return result.status, json.loads(body) if body and mime.startswith("application/json") else body

    def call(self, path, status=200, **kwargs):
        code, body = self.request(path, **kwargs)
        expect(code,status,path)
        return body

    def login(self, env, actor):
        challenge = self.call("/api/auth/csrf")
        result = self.call("/api/auth/login",method="POST",headers={challenge["headerName"]:challenge["token"]},
                           data={k.lower():env[f"AUTH_TEST_{actor}_{k}"] for k in ("EMAIL","PASSWORD")})
        self.token = result["accessToken"]
        return self

    def upload(self, status=201):
        boundary = uuid.uuid4().hex
        def chunk(kind, data):
            return struct.pack(">I",len(data))+kind+data+struct.pack(">I",zlib.crc32(kind+data))
        pixel=secrets.token_bytes(3)
        png=(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",8,8,8,2,0,0,0))
             +chunk(b"IDAT",zlib.compress((b"\x00"+pixel*8)*8))+chunk(b"IEND",b""))
        data = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="synthetic.png"\r\n'
                f'Content-Type: image/png\r\n\r\n').encode()+png+f'\r\n--{boundary}--\r\n'.encode()
        response=self.call(USER+"/uploads",status,method="POST",data=data,key=str(uuid.uuid4()),
                           media="multipart/form-data; boundary="+boundary)
        return response["attachmentId"] if status==201 else None


class Isolated:
    def __init__(self, directory):
        self.root = directory
        self.project = f"sakezuki-ops-it-{os.getpid()}-{secrets.token_hex(4)}"
        self.env = os.environ.copy()
        local_docker = "unix:///var/run/docker.sock"
        endpoint = subprocess.check_output(
            ["docker","context","inspect","--format","{{.Endpoints.docker.Host}}"],text=True,timeout=10).strip()
        if endpoint!=local_docker or self.env.get("DOCKER_HOST",local_docker)!=local_docker:
            raise RuntimeError("The rehearsal requires the local Docker socket")
        self.env.update(OPS_ROOT_PASSWORD=secrets.token_urlsafe(32), OPS_FIXTURE_DIR=str(directory / "objects"))
        for actor in ("LOGIN","SECOND","ADMIN","OTHER_ADMIN","LOAD0","LOAD1","LOAD2","LOAD3","LOAD4"):
            self.env[f"AUTH_TEST_{actor}_EMAIL"] = secrets.token_hex(12)+"@example.invalid"
            self.env[f"AUTH_TEST_{actor}_PASSWORD"] = secrets.token_urlsafe(25)
        self.passwords = {role: secrets.token_urlsafe(32) for role in ("backend","migrator","guide","reader","legacy","definer")}
        self.children = []
        self.console = []
        self.backend = None
        self.guide = None
        config = directory/"compose.yaml"
        config.write_text("""services:
  db:
    image: mysql:8.4
    environment:
      MYSQL_ROOT_PASSWORD: "${OPS_ROOT_PASSWORD:?required}"
    ports: ["127.0.0.1:3314:3306"]
    tmpfs: ["/var/lib/mysql"]
    healthcheck:
      test: ["CMD-SHELL", "MYSQL_PWD=$$MYSQL_ROOT_PASSWORD mysql --protocol=TCP -h127.0.0.1 -uroot -e 'SELECT 1' >/dev/null 2>&1"]
      interval: 2s
      timeout: 3s
      retries: 40
""")
        self.compose = ["docker","compose","--env-file","/dev/null","-p",self.project,"-f",str(config)]
        self.mysql = self.compose+["exec","-T","db","sh","-c",'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec "$@"',"fixture"]
        for port in (3314,8314):
            with socket.socket() as listener:
                listener.settimeout(1)
                if listener.connect_ex(("127.0.0.1",port))==0:
                    raise RuntimeError(f"Rehearsal port {port} already has a listener")
        self.classpaths = {}
        for part, filename in (("backend","auth-e2e-classpath.txt"),("tools","ugc-operational-classpath.txt")):
            self.classpaths[part] = (ROOT/part/"build"/filename).read_text().strip()

    def startup(self):
        report("project",name=self.project)
        subprocess.run(self.compose+["up","-d","--wait","--wait-timeout","100"],env=self.env,check=True)
        template = (ROOT/"scripts/catalog-db-roles.sql").read_text()
        bootstrap,self.table_grants = template.split("-- Table-specific grants (apply after Flyway).")
        _,grants = bootstrap.split("-- Schema-wide grants (apply before Flyway).")
        self.sql(";".join("CREATE DATABASE "+s for s in SCHEMAS.values())+";")
        self.sql(bootstrap.replace("__CATALOG_SCHEMA__",SCHEMAS["live"])
                 +"".join(grants.replace("__CATALOG_SCHEMA__",SCHEMAS[k]) for k in ("v5","restored")))
        for account,role in (("backend","backend_runtime"),("migrator","migrator"),("guide","guide_writer"),("reader","reader")):
            self.account(account,role)
        self.account("legacy")
        self.sql(f"GRANT SELECT, UPDATE ON {SCHEMAS['live']}.* TO 'catalog_it_legacy'@'%';")

    def account(self, account, role=None):
        name = f"'catalog_it_{account}'@'%'"
        commands = f"CREATE USER {name} IDENTIFIED BY '{self.passwords[account]}';"
        if role:
            commands += f"GRANT 'catalog_{role}' TO {name}; SET DEFAULT ROLE 'catalog_{role}' TO {name};"
        self.sql(commands)

    def sql(self, sql, schema=None):
        args = ["mysql","-uroot","--batch","--skip-column-names","--binary-as-hex","--default-character-set=utf8mb4"]
        if schema:
            args.append(SCHEMAS[schema])
        result = subprocess.run(self.mysql+args, input=sql,text=True,capture_output=True,env=self.env,timeout=35)
        if result.returncode:
            # Account DDL can contain credential literals. Never print mysql's failing statement.
            error = re.search(r"ERROR (\d+)",result.stderr)
            raise RuntimeError("Isolated MySQL command rejected ("+(error[1] if error else "unknown")+")")
        return result.stdout.strip()

    def java(self, part, cls, *args, schema="live", role="backend", pipe=False, worker=False, password=None):
        env = self.env | {
            "AUTH_TEST_JDBC_URL": f"jdbc:mysql://127.0.0.1:3314/{SCHEMAS[schema]}?serverTimezone=UTC",
            "AUTH_TEST_CATALOG_BACKEND_PASSWORD": self.passwords["backend"],
            "OPS_SQL_USER": "catalog_it_"+role,
            "OPS_SQL_PASSWORD": password or self.passwords[role],
            "OPS_GUIDE_PASSWORD": password or self.passwords["guide"],
            "OPS_WORKER": str(worker).lower(),
        }
        argfile = self.root/f"java-{len(self.children)}.args"
        argfile.write_text('-cp\n"'+self.classpaths[part]+'"\n'+cls+'\n')
        stderr = open(self.root/f"java-{len(self.children)}.err","w+")
        self.console.append(stderr)
        child = start_owned(["java","@"+str(argfile),*args],cwd=ROOT/part,env=env,
                            stdin=subprocess.PIPE if pipe else subprocess.DEVNULL,
                            stdout=subprocess.PIPE if pipe else stderr,stderr=stderr,text=True)
        self.children.append(child)
        return child

    def probe(self,*args,pipe=False,**kwargs):
        process = self.java("backend","com.sakezuki.backend.auth.UgcOperationalProbe",*args,pipe=pipe,**kwargs)
        if pipe:
            return process
        if process.wait(timeout=80):
            raise RuntimeError("Backend rehearsal probe failed; see the sanitized local diagnostics")
        return process

    def start_backend(self,schema="live",worker=True):
        self.backend = self.java("backend","com.sakezuki.backend.auth.AuthE2eServer","--operational",
                                 schema=schema,worker=worker)
        wait_http(BASE+"/api/health/ready",self.backend)
        return self.backend

    def stop(self, child, crash=False):
        if child.poll() is None and crash:
            os.killpg(child.pid,signal.SIGKILL)
            child.wait(timeout=10)
        elif child.poll() is None:
            stop_owned(child)

    def close(self):
        try:
            for child in reversed(self.children):
                self.stop(child)
        finally:
            for log in self.console:
                log.close()
            subprocess.run(self.compose+["down","--volumes"],env=self.env,check=True,timeout=45)

    def restore(self, source, target):
        assert source=="live" and target in ("v5","restored")
        backup = self.root/(target+".sql")
        started = time.monotonic()
        args = ["mysqldump","-uroot","--single-transaction","--no-tablespaces","--set-gtid-purged=OFF",SCHEMAS[source]]
        with backup.open("wb") as output:
            subprocess.run(self.mysql+args,stdout=output,env=self.env,check=True,timeout=60)
        dump_seconds = time.monotonic()-started
        raw = backup.read_bytes()
        assert b"flyway_schema_history" in raw
        # mysqldump can schema-qualify view dependencies. Restrict rewriting to the harness's fixed name.
        rebased = raw.replace(f"`{SCHEMAS[source]}`".encode(),f"`{SCHEMAS[target]}`".encode())
        started=time.monotonic()
        subprocess.run(self.mysql+["mysql","-uroot",SCHEMAS[target]],input=rebased,
                       env=self.env,check=True,timeout=60,capture_output=True)
        report("mysql_restore",target=target,bytes=len(raw),sha256=hashlib.sha256(raw).hexdigest(),
               dump_s=round(dump_seconds,3),restore_s=round(time.monotonic()-started,3))

    def set_guide(self,password=None):
        self.guide=self.java("tools","com.sakezuki.tools.repository.UgcGuideOperationalProbe",pipe=True,password=password)
        expect(line(self.guide), "GUIDE_READY","Guide preflight")
        return self.guide


def line(child, command=None):
    if command is not None:
        child.stdin.write(command+"\n")
        child.stdin.flush()
    with selectors.DefaultSelector() as control:
        control.register(child.stdout,selectors.EVENT_READ)
        if not control.select(timeout=15):
            raise RuntimeError("Rehearsal process produced no result")
        result=child.stdout.readline().strip()
        if not result:
            raise RuntimeError("Rehearsal process exited before reporting")
        return result


def snapshot(fixture,schema,version):
    tables = ["SAKE","BREWERY","BRAND","SAKE_RECOMMEND_PROFILE","MEMBER","CREDIT_LEDGER","CREDIT_ACCOUNT","RECOMMEND_SAKE","RECOMMEND_FOOD"]
    if version>=14:
        tables += ["SAKE_SOURCE","BREWERY_SOURCE","BRAND_SOURCE","CATALOG_SUBMISSION","SUBMISSION_REVISION","SUBMISSION_EVENT",
                   "SUBMISSION_APPROVAL","SUBMISSION_IMAGE_APPROVAL_JOB","IMAGE_RIGHTS_EVENT","IMAGE_OBJECT","SAKE_IMAGE",
                   "RECOMMEND_REQUEST","flyway_schema_history"]
    if version >= 16:
        tables += ["CATALOG_IMAGE_RUN","CATALOG_IMAGE_JOB"]
    if version >= 22:
        tables += ["CREDIT_GRANT","CREDIT_RECONCILIATION","CREDIT_DAILY_USAGE"]
    if version >= 23:
        tables += ["ONBOARDING_VERIFICATION_ATTEMPT","ONBOARDING_RATE_LIMIT"]
    if version >= 24:
        tables += ["ACCOUNT_SECURITY_INTENT","ACCOUNT_SECURITY_RATE","ACCOUNT_SECURITY_AUDIT"]
    if version >= 25:
        tables += ["AUTH_TOKEN_FAMILY","AUTH_REFRESH_TOKEN"]
    if version >= 26:
        tables += ["MEMBER_LIFECYCLE_GUARD","MEMBER_WITHDRAWAL","MEMBER_ADMIN_AUDIT"]
    if version >= 27:
        tables += ["MEMBER_BENEFIT_GUARD","SOCIAL_INITIAL_BENEFIT","MEMBER_WITHDRAWAL_EVIDENCE","MEMBER_OBJECT_ERASURE"]
    if version >= 28:
        tables += ["SUBMISSION_IMAGE_EDIT","SUBMISSION_IMAGE_EDIT_REQUEST","SUBMISSION_IMAGE_SELECTION","SUBMISSION_MATERIAL_LICENSE","UGC_IMAGE_STOP"]
    if version >= 29:
        tables += ["RECOMMEND_CANDIDATE_EVALUATION"]
    if version >= 30:
        tables += ["SAKE_CHANGE_HISTORY"]
    if version >= 31:
        tables += ["SAKE_IMAGE_CHANGE_JOB"]
    if version >= 33:
        tables += ["RECOMMEND_OBSERVATION"]
    columns = {"CREDIT_LEDGER": "id,member_no,reference_id,kind,delta,balance_after,created_at_epoch"}
    return {table: hashlib.sha256(
                fixture.sql(f"SELECT {columns.get(table, '*')} FROM `{table}` ORDER BY "
                            + ("id" if table in {"MEMBER_LIFECYCLE_GUARD", "MEMBER_BENEFIT_GUARD"} else "1,2"),schema)
                .encode()).hexdigest() for table in tables}


def transition(f):
    f.probe("migrate","5",role="migrator")
    f.probe("seed")
    baseline = snapshot(f,"live",5)
    old = f.probe("session",role="legacy",pipe=True)
    sentinel = f.probe("session",pipe=True)
    old_id = int(line(old).split()[1])
    line(sentinel)
    expect(line(old,"write"),"WROTE","legacy baseline")
    f.restore("live","v5")
    expect(snapshot(f,"v5",5),baseline,"V5 restored data")
    f.probe("validate","5",schema="v5",role="migrator")

    f.sql("ALTER USER 'catalog_it_legacy'@'%' ACCOUNT LOCK;")
    blocked = f.probe("session",role="legacy",pipe=True)
    expect(line(blocked),"DENIED 3118","old login")
    expect(line(old,"write"),"WROTE","already connected user after ACCOUNT LOCK")
    expect(f.sql(f"SELECT USER FROM information_schema.PROCESSLIST WHERE ID={old_id}"),"catalog_it_legacy","connection ownership")
    f.sql(f"KILL CONNECTION {old_id};")
    if not line(old,"write").startswith("DENIED "):
        raise RuntimeError("Killed connection wrote again")
    expect(line(sentinel,"ping"),"ALIVE","sentinel after targeted disconnect")
    f.stop(sentinel)
    f.stop(old)

    f.probe("migrate",str(RUNTIME_SCHEMA_VERSION),role="migrator")
    f.probe("validate",str(RUNTIME_SCHEMA_VERSION),role="migrator")
    expect(f.sql("SELECT COUNT(*) FROM flyway_schema_history WHERE success","live"),str(RUNTIME_SCHEMA_VERSION),"history")
    expect(f.sql("SELECT COUNT(*) FROM SAKE","live"),"10337","seed preservation")
    for table in ("MEMBER","CREDIT_LEDGER","CREDIT_ACCOUNT","RECOMMEND_SAKE","RECOMMEND_FOOD"):
        if table == "CREDIT_LEDGER":
            columns = "id,member_no,reference_id,kind,delta,balance_after,created_at_epoch"
            expect(f.sql(f"SELECT {columns} FROM CREDIT_LEDGER ORDER BY id","live"),
                   f.sql(f"SELECT {columns} FROM CREDIT_LEDGER ORDER BY id","v5"),"upgrade "+table)
        else:
            expect(snapshot_table(f,"live",table),snapshot_table(f,"v5",table),"upgrade "+table)
    f.sql(f.table_grants.replace("__CATALOG_SCHEMA__",SCHEMAS["live"]))
    f.sql("ALTER USER 'catalog_it_migrator'@'%' ACCOUNT LOCK;")
    f.set_guide()
    f.stop(f.guide)
    stale=f.passwords["guide"]
    f.passwords["guide"]=secrets.token_urlsafe(32)
    f.sql("ALTER USER 'catalog_it_guide'@'%' IDENTIFIED BY '"+f.passwords["guide"]+"';")
    rejected = f.java("tools","com.sakezuki.tools.repository.UgcGuideOperationalProbe",pipe=True,password=stale)
    expect(rejected.wait(timeout=15)!=0,True,"rotated old credential")
    f.set_guide()
    report("transition",v5_backup_verified=True,migrated=RUNTIME_SCHEMA_VERSION,old_login_code=3118,
           old_connection_survived_lock=True,owned_session_disconnected=True,sentinel_alive=True,guide_rotated=True)


def snapshot_table(f,schema,table):
    # Compare the same V5 fields after upgrade. Recovery snapshots still include all runtime columns.
    columns = "no,email,password,name,address1,address2,phone,status,created_at,updated_at" if table == "MEMBER" else "*"
    return hashlib.sha256(f.sql(f"SELECT {columns} FROM `{table}` ORDER BY 1,2",schema).encode()).hexdigest()


def actors(f):
    return Client().login(f.env,"LOGIN"), Client().login(f.env,"ADMIN")


def submit(user,name,asset=None,brewery=1):
    data = {"sake":{"ja":name,"ko":name},"brewery":{"existingNo":brewery},"designation":"OPS_SYNTHETIC",
            "sakeMeter":{"min":-1.123,"max":0},"acidity":{"min":0}}
    if asset:
        data.update(attachmentId=asset,imageRights="synthetic",imageConsent=True)
    return user.call(USER,201,method="POST",data=data,key=str(uuid.uuid4()))["id"],data


def approve(admin,submission,*,asset=None,version=0,rev=1,status=200,key=None):
    data = dict(expectedVersion=version,revisionNo=rev,identityConfirmed=True,reason="Operational rehearsal")
    endpoint="/approvals"
    if asset:
        data.update(attachmentId=asset,rights=dict(decision="GRANTED",scope="PUBLIC_WEB",
                    evidence="synthetic grant",validFrom="2020-01-01T00:00:00Z"))
        endpoint="/image-approvals"
    return admin.call(ADMIN+"/"+submission+endpoint,status,method="POST",data=data,key=key or str(uuid.uuid4()))


def job(admin,submission,state,seconds=18):
    return await_value(lambda: actual if (actual:=admin.call(f"{ADMIN}/{submission}/approval-job"))["state"]==state else None,
                       seconds,state)


def guide_write(f,key,name):
    fields=line(f.guide,f"{key}\t{name}").split()
    expect(fields[0],"RESULT","Guide result")
    return fields[1],int(fields[2])/1e6,int(fields[3])/1e6,int(fields[4])


def force_delivery(admin,asset,enabled):
    admin.call("/api/admin/e2e-delivery?"+urllib.parse.urlencode({"asset":asset,"fail":str(enabled).lower()}),204,method="POST")


def lifecycle(f):
    user,admin=actors(f)
    plain,data=submit(user,"Ops text-only")
    expect(f.sql("SELECT COUNT(*) FROM SAKE WHERE name_ja='Ops text-only'","live"),"0","unpublished")
    key=str(uuid.uuid4())
    receipt=approve(admin,plain,key=key)
    expect(approve(admin,plain,key=key),receipt,"approval receipt replay")
    no=receipt["sakeNo"]
    expect(Client().call(f"/api/sake/{no}")["nameJa"],data["sake"]["ja"],"public detail")
    if no not in admin.call("/api/admin/ops-candidates?type=OPS_SYNTHETIC"):
        raise RuntimeError("Approved sake absent from actual recommendation mapper results")
    user.call("/api/recommend/sake",method="POST",data={"food":"ops cached food"},key=str(uuid.uuid4()))
    user.call("/api/user/account")
    user.call("/api/user/recommendations")

    revise,draft=submit(user,"Ops revision before")
    admin.call(f"{ADMIN}/{revise}/decisions",method="POST",key=str(uuid.uuid4()),
               data=dict(expectedVersion=0,revisionNo=1,decision="REQUEST_REVISION",reason="Synthetic revision"))
    draft["sake"]["ja"]="Ops revision after"
    user.call(f"{USER}/{revise}/revisions",201,method="POST",key=str(uuid.uuid4()),
              data=dict(expectedVersion=1,data=draft))
    approve(admin,revise,version=2,rev=1,status=409)
    revised=approve(admin,revise,version=2,rev=2)
    expect(Client().call(f"/api/sake/{revised['sakeNo']}")["nameJa"],"Ops revision after","revised public name")
    expect(f.sql(f"SELECT payload->>'$.sake.ja' FROM SUBMISSION_REVISION WHERE submission_id='{revise}' ORDER BY revision_no","live"),
           "Ops revision before\nOps revision after","immutable revisions")

    asset=user.upload()
    sub,_=submit(user,"Ops image retained",asset)
    Client().call(f"{ADMIN}/{sub}/attachments/{asset}",401)
    admin.call(f"{ADMIN}/{sub}/attachments/{asset}")
    force_delivery(admin,asset,True)
    started=approve(admin,sub,asset=asset,status=202)
    failed=job(admin,sub,"RETRYABLE_FAILURE")
    expect(failed["failureCode"],"DELIVERY_PUT_IO","transient storage failure")
    force_delivery(admin,asset,False)
    admin.call(f"{ADMIN}/{sub}/approval-job/{started['id']}/retry",method="POST")
    published=job(admin,sub,"COMPLETED")["approval"]["sakeNo"]
    image=f"/api/images/sakes/{published}/{asset}"
    original=Client().call(image)
    expect(isinstance(original,bytes),True,"public image")

    revoked_asset=user.upload()
    revoked_sub,_=submit(user,"Ops revoked image",revoked_asset)
    approve(admin,revoked_sub,asset=revoked_asset,status=202)
    revoked_no=job(admin,revoked_sub,"COMPLETED")["approval"]["sakeNo"]
    admin.call("/api/admin/ops-revoke-image?asset="+revoked_asset,method="POST")
    Client().call(f"/api/images/sakes/{revoked_no}/{revoked_asset}",404)

    # A committed Guide row blocks a newly submitted identical name within the same brewery.
    expect(guide_write(f,900001,"Ops Guide Stable")[0],"OK","Guide insert")
    expect(guide_write(f,900001,"Ops Guide Stable")[0],"OK","Guide refresh")
    brewery=int(f.sql("SELECT no FROM BREWERY WHERE source_id='OpsBrewery'","live"))
    second=Client().login(f.env,"SECOND")
    clash,_=submit(second,"Ops Guide Stable",brewery=brewery)
    approve(admin,clash,status=409)
    reverse,_=submit(second,"Ops UGC Wins",brewery=brewery)
    approve(admin,reverse)
    expect(guide_write(f,900002,"Ops UGC Wins")[0],"NAME_COLLISION","Guide reverse conflict")
    report("lifecycle",approved_text=no,approved_image=published,immutable_revision=2,retry_attempts=failed["attempts"],
           rights_revoked=True,guide_conflicts=2)
    return image,original,revoked_no,revoked_asset


def audit(f,schema):
    checks = {
        "approved_without_ledger": "SELECT COUNT(*) FROM CATALOG_SUBMISSION s LEFT JOIN SUBMISSION_APPROVAL a ON a.submission_id=s.id WHERE (s.status='APPROVED')<>(a.submission_id IS NOT NULL)",
        "completed_without_ledger": "SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB j LEFT JOIN SUBMISSION_APPROVAL a ON a.submission_id=j.submission_id AND a.sake_no=j.result_sake_no WHERE j.state='COMPLETED' AND a.submission_id IS NULL",
        "approval_profile_missing": "SELECT COUNT(*) FROM SUBMISSION_APPROVAL a LEFT JOIN SAKE_RECOMMEND_PROFILE p ON p.sake_no=a.sake_no WHERE p.sake_no IS NULL",
        "guide_brand_parent": "SELECT COUNT(*) FROM SAKE s JOIN BRAND b ON s.brand_no=b.no WHERE s.source_id>=900000 AND s.source_id<1000000 AND s.brewery_no<>b.brewery_no",
        "guide_source_missing": "SELECT COUNT(*) FROM SAKE s WHERE s.source_id BETWEEN 900000 AND 999999 AND NOT EXISTS (SELECT 1 FROM SAKE_SOURCE x WHERE x.sake_no=s.no AND x.source_system='SAKE_GUIDE' AND x.external_key=CAST(s.source_id AS CHAR))",
        "credit_difference": """SELECT COUNT(*) FROM CREDIT_ACCOUNT a
            LEFT JOIN CREDIT_RECONCILIATION c ON c.member_no=a.member_no WHERE c.member_no IS NULL
            OR a.balance<>(SELECT COALESCE(SUM(g.remaining),0) FROM CREDIT_GRANT g WHERE g.member_no=a.member_no)
            OR a.balance<>c.baseline_balance+(SELECT COALESCE(SUM(l.delta),0) FROM CREDIT_LEDGER l
                WHERE l.member_no=a.member_no AND l.id>c.baseline_ledger_id)""",
        "public_without_current_grant": "SELECT COUNT(*) FROM PUBLIC_SAKE_IMAGE p LEFT JOIN IMAGE_CURRENT_PUBLIC_GRANT g ON p.asset_id=g.asset_id WHERE g.id IS NULL",
        "duplicate_fixture_names": "SELECT COUNT(*) FROM (SELECT 1 FROM SAKE WHERE name_ja LIKE 'Ops %' GROUP BY brewery_no,name_ja HAVING COUNT(*)>1) d",
        "partial_guide_graph": "SELECT COUNT(*) FROM BRAND b WHERE b.source_id LIKE 'OpsBrand%' AND NOT EXISTS (SELECT 1 FROM SAKE s WHERE s.brand_no=b.no)",
        "duplicate_active_jobs": "SELECT COUNT(*) FROM (SELECT submission_id FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE active_submission IS NOT NULL GROUP BY submission_id HAVING COUNT(*)>1) d",
        "approval_sources_missing": "SELECT COUNT(*) FROM SUBMISSION_APPROVAL a LEFT JOIN SAKE_SOURCE s ON s.sake_no=a.sake_no AND s.source_system='USER_SUBMISSION' WHERE s.no IS NULL",
        "overdue_jobs": "SELECT COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE due_at<UTC_TIMESTAMP(6)-INTERVAL 30 SECOND",
    }
    result={name:int(f.sql(sql,schema)) for name,sql in checks.items()}
    report("integrity",schema=schema,**result)
    expect(sum(result.values()),0,"integrity violations")


def engine_status(f):
    output=f.sql("SHOW GLOBAL STATUS WHERE Variable_name IN "
                 "('Innodb_row_lock_waits','Innodb_row_lock_time','Innodb_deadlocks')")
    engine=f.sql("SELECT NAME,`COUNT` FROM INFORMATION_SCHEMA.INNODB_METRICS "
                 "WHERE NAME IN ('lock_deadlocks','lock_timeouts') AND STATUS='enabled'")
    return {key:int(value) for key,value in (line.split() for line in (output+"\n"+engine).splitlines() if line)}


def load(f,durations):
    stopped=Event()
    # Do not raise asynchronously while ThreadPoolExecutor is registering a new worker.
    handlers={sig:signal.signal(sig,lambda _signum,_frame: stopped.set())
              for sig in (signal.SIGINT,signal.SIGTERM)}
    try:
        exercise_load(f,durations,stopped)
        if stopped.is_set():
            raise KeyboardInterrupt
    finally:
        for sig,handler in handlers.items():
            signal.signal(sig,handler)


def exercise_load(f,durations,stopped):
    read=Client()
    _,admin=actors(f)
    load_users=[Client().login(f.env,"LOAD"+str(i)) for i in range(5)]
    metrics_client=Client().login(f.env,"OTHER_ADMIN")
    guide_counter=0
    write_counter=0
    for label,duration,gap in zip(("baseline","mixed","burst"),durations,(.9,.45,.14),strict=True):
        if stopped.is_set():
            raise KeyboardInterrupt
        events=defaultdict(list)
        queue=[]
        cpu=[]
        metrics=[]
        engine_before=engine_status(f)
        started=time.monotonic()
        deadline=started+duration

        def public():
            while not stopped.is_set() and time.monotonic()<deadline:
                start=time.monotonic()
                read.call("/api/sake/list?fd=Ops&size=8")
                events["public"].append((time.monotonic()-start)*1000)
                start=time.monotonic()
                read.call("/api/sake/1")
                events["public_detail"].append((time.monotonic()-start)*1000)
                stopped.wait(gap)

        def writes():
            nonlocal write_counter
            next_write=started
            writes_left=8 if label=="mixed" and duration>=60 else 1
            while not stopped.is_set() and time.monotonic()<deadline:
                if writes_left and time.monotonic()>=next_write:
                    writes_left-=1
                    write_counter+=1
                    actor=load_users[(write_counter-1)%len(load_users)]
                    first_image=label=="mixed" and not events["image_enqueue"]
                    with_image=first_image or write_counter%2==0
                    name=("Ops workload image" if first_image else "Ops workload "+str(write_counter))
                    before=time.monotonic()
                    asset=actor.upload() if with_image else None
                    if asset:
                        events["upload"].append((time.monotonic()-before)*1000)
                    before=time.monotonic()
                    submission,_=submit(actor,name,asset)
                    events["user_submission"].append((time.monotonic()-before)*1000)
                    before=time.monotonic()
                    approve(admin,submission,asset=asset,status=202 if asset else 200)
                    events["image_enqueue" if asset else "text_approval"].append((time.monotonic()-before)*1000)
                    if asset:
                        start=time.monotonic()
                        job(admin,submission,"COMPLETED")
                        events["wait_completion"].append((time.monotonic()-start)*1000)
                    next_write+=duration/(9 if label=="mixed" else 2)
                start=time.monotonic()
                admin.call(ADMIN+"?size=8")
                events["admin_read"].append((time.monotonic()-start)*1000)
                start=time.monotonic()
                admin.call("/api/admin/ops-candidates?type=OPS_SYNTHETIC")
                events["recommend_candidates"].append((time.monotonic()-start)*1000)
                stopped.wait(gap*2)

        def guide():
            nonlocal guide_counter
            while not stopped.is_set() and time.monotonic()<deadline:
                guide_counter+=1
                variant=guide_counter%5
                key=900001
                name="Ops Guide Stable" if variant!=1 else "Ops Guide Renamed"
                if variant==2:
                    key=910000+guide_counter
                    name="Ops Guide New "+str(guide_counter)
                elif variant==3:
                    key=910000+guide_counter
                    name="Ops UGC Wins"
                before=time.monotonic()
                result,wait,held,retries=guide_write(f,key,name)
                expect(result,"NAME_COLLISION" if variant==3 else "OK","Guide workload")
                events[result].append((time.monotonic()-before)*1000)
                events["v9_wait"].append(wait)
                events["v9_hold"].append(held)
                events["retry"].append(retries)
                stopped.wait(gap)

        def sample():
            while not stopped.is_set() and time.monotonic()<deadline:
                current = f.sql("""
                    SELECT COUNT(*),COALESCE(MAX(GREATEST(0,TIMESTAMPDIFF(MICROSECOND,due_at,UTC_TIMESTAMP(6)))),0)
                    FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE active_submission IS NOT NULL
                    ""","live").split()
                queue.append((int(current[0]),int(current[1])/1000))
                processes=subprocess.check_output(["ps","-p",f"{f.backend.pid},{f.guide.pid}",
                                                  "-o","pid=,rss=,cputimes="],text=True)
                cpu.append([line.split() for line in processes.splitlines()])
                metrics.append(metrics_client.call("/api/admin/ops-metrics"))
                stopped.wait(min(5,max(0,deadline-time.monotonic())))

        with ThreadPoolExecutor(max_workers=4) as pool:
            try:
                tasks=[pool.submit(fn) for fn in (public,writes,guide,sample)]
                for task in as_completed(tasks):
                    task.result()
            except BaseException:
                stopped.set()
                raise
        if stopped.is_set():
            raise KeyboardInterrupt
        elapsed=time.monotonic()-started
        counts={name:len(values) for name,values in events.items() if not name.startswith("v9_") and name not in ("retry","wait_completion")}
        engine_after=engine_status(f)
        report("load",phase=label,seconds=round(elapsed,3),count=counts,rps=round(sum(counts.values())/elapsed,2),
               latency_ms={name:stats(values) for name,values in events.items() if name!="retry"},
               db_retries=sum(events["retry"]),db_delta={k:engine_after[k]-v for k,v in engine_before.items()},
               pool_heap_peak={k:max(row[k] for row in metrics) for k in metrics[0]},max_active=max(row[0] for row in queue),oldest_due_ms=max(row[1] for row in queue),
               stored_object_bytes=sum(p.stat().st_size for p in Path(f.env["OPS_FIXTURE_DIR"]).rglob("*") if p.is_file()),
               mysql_tmpfs_kib=int(subprocess.check_output(f.compose+["exec","-T","db","du","-sk","/var/lib/mysql"],
                                                            env=f.env,text=True,timeout=10).split()[0]),
               processes_first=cpu[0],processes_last=cpu[-1],
               peak_rss_kib={str(pid):max(int(row[1]) for sample in cpu for row in sample if int(row[0])==pid)
                             for pid in (f.backend.pid,f.guide.pid)})
    audit(f,"live")


def swap_definers(f,facts):
    public_path,original,_,_=facts
    _,admin=actors(f)
    staged=Client().login(f.env,"LOAD4")
    asset=staged.upload()
    submission,_=submit(staged,"Ops definer staging",asset)
    expect(isinstance(admin.call(f"{ADMIN}/{submission}/attachments/{asset}"),bytes),True,"preview before definer swap")
    needs,_=submit(staged,"Ops waiting for member revision")
    admin.call(f"{ADMIN}/{needs}/decisions",method="POST",key=str(uuid.uuid4()),
               data=dict(expectedVersion=0,revisionNo=1,decision="REQUEST_REVISION",reason="Synthetic revision"))
    definitions={}
    f.account("definer")
    f.sql("ALTER USER 'catalog_it_definer'@'%' ACCOUNT LOCK;")
    for view in VIEWS:
        columns=f.sql("SHOW CREATE VIEW "+view,"live").split("\t")
        definitions[view]=columns[1]
    objects=f.sql("""
        SELECT DISTINCT TABLE_NAME FROM INFORMATION_SCHEMA.VIEW_TABLE_USAGE
        WHERE VIEW_SCHEMA=DATABASE() AND TABLE_SCHEMA=DATABASE()
        ""","live").splitlines()
    for name in objects:
        if not re.fullmatch(r"[A-Z_]+",name):
            raise RuntimeError("Unexpected view dependency")
        f.sql(f"GRANT SELECT ON {SCHEMAS['live']}.`{name}` TO 'catalog_it_definer'@'%';")
    try:
        for view,ddl in definitions.items():
            modified,n=re.subn(r"DEFINER=`catalog_it_migrator`@`%`","DEFINER=`catalog_it_definer`@`%`",ddl)
            expect(n,1,"original definer")
            f.sql(modified.replace("CREATE ","CREATE OR REPLACE ",1),"live")
        expect(Client().call(public_path),original,"public image after definer swap")
        expect(isinstance(admin.call(f"{ADMIN}/{submission}/attachments/{asset}"),bytes),True,"preview under new definer")
        for view in VIEWS:
            expect(f.sql(f"SELECT DEFINER FROM INFORMATION_SCHEMA.VIEWS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='{view}'","live"),
                   "catalog_it_definer@%","definer switch")
    finally:
        for ddl in definitions.values():
            f.sql(ddl.replace("CREATE ","CREATE OR REPLACE ",1),"live")
    expect(Client().call(public_path),original,"public image after definer restoration")
    report("definer",replaced=len(definitions),restored=len(definitions),select_dependencies=len(objects))


def recover(f,facts):
    public,original,revoked_no,revoked_asset=facts
    user,admin=actors(f)
    second=Client().login(f.env,"SECOND")
    broken=second.upload()
    pending,_=submit(second,"Ops recover from lease",broken)

    # A separate fixture reaches RETRYABLE_FAILURE before the main worker crash boundary.
    retry_asset=user.upload()
    retry_sub,_=submit(user,"Ops restore retryable",retry_asset)
    force_delivery(admin,retry_asset,True)
    approve(admin,retry_sub,asset=retry_asset,status=202)
    retry=job(admin,retry_sub,"RETRYABLE_FAILURE")
    root=Path(f.env["OPS_FIXTURE_DIR"])
    flag=root/("pause-"+broken)
    flag.touch()
    current=approve(admin,pending,asset=broken,status=202)
    await_value(lambda: flag.with_suffix(".reached").exists(),12,"durable object before commit")
    Client().login(f.env,"LOAD0").upload(503)
    f.stop(f.backend,crash=True)
    f.stop(f.guide)
    flag.unlink()
    row=f.sql(f"SELECT state,attempts,generation FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE id={current['id']}","live")
    expect(row,"PROCESSING\t1\t1","recorded interrupted lease")
    object_path=next((root/"delivery"/"asset"/broken).glob("*/*"))
    saved=hashlib.sha256(object_path.read_bytes()).hexdigest()
    states=f.sql("SELECT status,COUNT(*) FROM CATALOG_SUBMISSION GROUP BY status","live")
    present=f.sql("SELECT state,COUNT(*) FROM SUBMISSION_IMAGE_APPROVAL_JOB GROUP BY state","live")
    if not all(kind in states for kind in ("PENDING","NEEDS_REVISION","APPROVED")) or not all(
            kind in present for kind in ("RETRYABLE_FAILURE","PROCESSING","COMPLETED")):
        raise RuntimeError("Backup lacks required submission or worker states")
    before=snapshot(f,"live",RUNTIME_SCHEMA_VERSION)
    f.restore("live","restored")
    expect(snapshot(f,"restored",RUNTIME_SCHEMA_VERSION),before,"runtime schema restored data")
    expect(f.sql("SELECT COUNT(*) FROM INFORMATION_SCHEMA.VIEW_TABLE_USAGE "
                 "WHERE VIEW_SCHEMA=DATABASE() AND TABLE_SCHEMA<>DATABASE()","restored"),
           "0","restored views have no source-schema dependency")
    clone=f.root/"restored-objects"
    shutil.copytree(root,clone)
    f.env["OPS_FIXTURE_DIR"]=str(clone)
    f.sql("ALTER USER 'catalog_it_migrator'@'%' ACCOUNT UNLOCK;")
    try:
        f.probe("validate",str(RUNTIME_SCHEMA_VERSION),schema="restored",role="migrator")
    finally:
        f.sql("ALTER USER 'catalog_it_migrator'@'%' ACCOUNT LOCK;")
    f.start_backend(schema="restored",worker=False)
    user,admin=actors(f)
    expect(Client().call(public),original,"restored public image")
    Client().call(f"/api/images/sakes/{revoked_no}/{revoked_asset}",404)
    user.call("/api/user/account")
    user.call("/api/user/recommendations")
    user.call(USER)
    expect(admin.call(f"{ADMIN}/{pending}/approval-job")["attempts"],1,"restored processing attempt")

    # An object from outside the restored DB cannot acquire a public reference by existing alone.
    copied=clone/"delivery"/"asset"/broken/object_path.relative_to(object_path.parents[1])
    expect(copied.exists(),True,"restored unreferenced delivery")
    Client().call("/api/images/sakes/1/"+broken,404)
    no_rights=f.sql("""
        SELECT a.asset_id FROM SUBMISSION_ATTACHMENT a
        JOIN SUBMISSION_REVISION r ON r.attachment_id=a.id
        WHERE r.payload->>'$.sake.ja'='Ops definer staging'
        ""","restored")
    expect(f.sql(f"SELECT COUNT(*) FROM IMAGE_RIGHTS_EVENT WHERE asset_id='{no_rights}'","restored"),"0","unreviewed rights")
    path=next((clone/"staging"/"asset"/no_rights).glob("*/*"))
    ungranted=clone/"delivery"/path.relative_to(clone/"staging")
    ungranted.parent.mkdir(parents=True)
    shutil.copyfile(path,ungranted)
    Client().call("/api/images/sakes/1/"+no_rights,404)

    workload=f.sql("""
        SELECT CONCAT('/api/images/sakes/', p.sake_no, '/', p.asset_id)
        FROM PUBLIC_SAKE_IMAGE p JOIN SAKE s ON s.no=p.sake_no WHERE s.name_ja='Ops workload image'
        ""","restored")
    if not workload:
        raise RuntimeError("Expected a separate published image for corruption")
    for damaged_path, missing in ((public,True),(workload,False)):
        managed=damaged_path.split("/")[-1]
        sake_no=int(damaged_path.split("/")[-2])
        f.sql(f"UPDATE SAKE SET image_url='https://example.invalid/fixture.png' WHERE no={sake_no}","restored")
        image_file=next((clone/"delivery"/"asset"/managed).glob("*/*"))
        correct=image_file.read_bytes()
        if missing:
            image_file.unlink()
        else:
            image_file.write_bytes(correct[:-1]+bytes([correct[-1]^1]))
        Client().call(damaged_path,503)
        image_file.write_bytes(correct)
        Client().call(damaged_path,404)
        detail=Client().call("/api/sake/"+damaged_path.split("/")[-2])
        expect(detail["imageUrl"],None,"damaged managed image cannot fall back")
    # 복원 검증 중 자동 백오프가 만료돼도 수동 재시도 전에는 이 fixture를 선점할 수 없게 한다.
    expect(f.sql(
        f"UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)+INTERVAL 1 DAY "
        f"WHERE id={retry['id']} AND state='RETRYABLE_FAILURE'; SELECT ROW_COUNT();","restored"),
        "1","park restored retry until manual request")

    # 수동 재시도 API는 Worker가 활성일 때 사용하고 중단된 다른 작업의 lease는 그대로 둔다.
    f.stop(f.backend)
    f.start_backend(schema="restored",worker=True)
    user,admin=actors(f)
    retry_job=admin.call(f"{ADMIN}/{retry_sub}/approval-job")
    expect(retry_job["state"],"RETRYABLE_FAILURE","restored manual retry state")
    admin.call(f"{ADMIN}/{retry_sub}/approval-job/{retry['id']}/retry",method="POST")
    job(admin,retry_sub,"COMPLETED")
    expect(admin.call(f"{ADMIN}/{pending}/approval-job")["attempts"],1,"unexpired lease after another job completes")
    # Expedite only the fixture's persisted lease using DB time; no change to Worker lease policy.
    f.sql(f"UPDATE SUBMISSION_IMAGE_APPROVAL_JOB SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id={current['id']} AND state='PROCESSING'","restored")
    complete=job(admin,pending,"COMPLETED")
    expect(complete["attempts"],2,"lease recovery attempt")
    expect(f.sql(f"SELECT generation FROM SUBMISSION_IMAGE_APPROVAL_JOB WHERE id={current['id']}","restored"),"2","lease generation")
    expect(hashlib.sha256(copied.read_bytes()).hexdigest(),saved,"same delivery bytes")
    expect(len(list((clone/"delivery"/"asset"/broken).glob("*/*"))),1,"same delivery key")
    recovered=f"/api/images/sakes/{complete['approval']['sakeNo']}/{broken}"
    Client().call(recovered)
    loss_user=Client().login(f.env,"LOAD4")
    vanished=loss_user.upload()
    vanished_sub,_=submit(loss_user,"Ops missing staging",vanished)
    next((clone/"staging"/"asset"/vanished).glob("*/*")).unlink()
    approve(admin,vanished_sub,asset=vanished,status=202)
    expect(job(admin,vanished_sub,"REQUIRES_REVIEW")["failureCode"],"STAGING_MISSING","missing staging review")

    audit(f,"restored")
    f.sql((ROOT/"scripts/ugc-operational-checks.sql").read_text(),"restored")
    report("recovery",preserved_tables=len(before),interrupted_job=current["id"],generation=2,
           retry_job=retry["id"],durable_object_reused=True,missing_and_corrupt_images_denied=True,revoked_denied=True,
           missing_staging_requires_review=True,permit_busy_503=True)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seconds",type=int,nargs=3,default=(300,900,180),metavar=("BASELINE","MIXED","BURST"))
    args=parser.parse_args()
    if not sys.platform.startswith("linux") or any(not 1<=value<=1200 for value in args.seconds) or sum(args.seconds)>1500:
        parser.error("Linux and three phases of 1–1,200 seconds, at most 1,500 in total, required")
    with tempfile.TemporaryDirectory(prefix="sakezuki-ugc-ops-") as directory:
        fixture=Isolated(Path(directory))
        try:
            fixture.startup()
            transition(fixture)
            fixture.start_backend(worker=False)
            Client().call("/api/sake/list")
            Client().login(fixture.env,"LOGIN").call("/api/user/account")
            fixture.stop(fixture.backend)
            fixture.start_backend(worker=True)
            facts=lifecycle(fixture)
            swap_definers(fixture,facts)
            load(fixture,args.seconds)
            recover(fixture,facts)
        except KeyboardInterrupt:
            raise
        except Exception:
            # Keep only bounded, sanitized line summaries; the fixture directory may contain DB fixtures.
            for log in fixture.console:
                log.flush()
                lines=Path(log.name).read_text(errors="replace").splitlines()
                for entry in lines[-35:]:
                    if any(key in entry for key in ("Exception","ERROR","Unable","SQL State","Error Code")):
                        sanitized=re.sub(r"'[^']*@example\.invalid'","'<fixture>'",entry)
                        for secret in (*fixture.passwords.values(),fixture.env["OPS_ROOT_PASSWORD"]):
                            sanitized=sanitized.replace(secret,"<redacted>")
                        print(sanitized,flush=True)
            raise
        finally:
            fixture.close()


if __name__=="__main__":
    signal.signal(signal.SIGTERM,interrupt)
    try:
        main()
    except KeyboardInterrupt:
        raise SystemExit(130)
