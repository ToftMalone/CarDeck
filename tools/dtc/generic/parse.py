import re
FIX = [("Performace","Performance"),("Intermitttent","Intermittent"),("InternalTemperature","Internal Temperature"),("Circuit /Open","Circuit/Open"),
       ("Short Circuit To","Circuit Short to"),("Short To","Short to"),("”",""),("“",""),("  "," "),("Insufficent","Insufficient"),("Perfomance","Performance"),("Overspeed /Air","Overspeed/Air"),("intermittent/Erratic","Intermittent/Erratic"),("BCircuit","B Circuit")]
# état final -> clé de traduction
STATES = ["Range/Performance","Intermittent/Erratic","Intermittent","Low","High","/Open","Open","Short to Ground","Short to Battery","Shorted",
 "Malfunction","Failure","Performance","Erratic","Low Voltage","High Voltage","Low Input","High Input","No Activity","No Signal",
 "Performance/Stuck Off","Performance/Stuck On","Stuck Open","Stuck Closed","Stuck On","Stuck Off","Stuck","Stuck/Open","Not Learned","Missing Calibration",
 "Performance/Too Low","Performance/Too High","Performance/Too Slow","Small Leak","High to Low","Low to High","Out Of Range","Out of Range","Over Temperature","Deterioration","Leak","Exceeded Learning Limit","Too Low","Too High","Slow Response","Mechanical","Range","Not Plausible"]
STATES = sorted(set(STATES), key=len, reverse=True)
MODS = ["Supply Voltage","Control","Sense","Feedback"]
ST = "|".join(re.escape(s) for s in STATES)
# [mod] Circuit [#] [state]  |  [mod] state  |  Open Circuit
CONDRE = re.compile(r"^(?P<stem>.+?)\s+(?:(?P<mod>" + "|".join(MODS) + r")\s+)?(?:(?P<circ>Circuit)(?:\s+(?P<cid>[A-Z])(?![\w]))?(?:\s*(?P<st1>" + ST + r"))?|(?P<st2>" + ST + r")|(?P<oc>Open Circuit))$")
TAIL = re.compile(r"\s*\b(?P<tail>(?:Bank \d+(?: Sensor \d+)?|Sensor \d+))$")
UPRE = re.compile(r"^(?P<pre>Lost Communications? With|Invalid Data Received From|Invalid Data From|Software Incompatibility With|Control Module Communication With)\s+(?P<mod>.+)$", re.I)
PRENORM = {"lost communication with":"Lost Communication With","lost communications with":"Lost Communication With","invalid data received from":"Invalid Data Received From","invalid data from":"Invalid Data Received From","software incompatibility with":"Software Incompatibility With","control module communication with":"Control Module Communication With"}
CYL = re.compile(r"^Cylinder (?P<n>\d+)\s*-?\s+(?P<rest>.+)$")
def ids(s):
    v=[]
    def rep(m): v.append(m.group(0)); return "#"
    s2=re.sub(r"(?<![\w/(])(?:[A-Z]|\d{1,2})(?![\w/)])", rep, s)
    return s2, v
def clean(t):
    for a,b in FIX: t=t.replace(a,b)
    return re.sub(r"\s+"," ",t).strip()
def parse(t):
    t=clean(t)
    d={"src":t}
    m=TAIL.search(t)
    if m and m.start()>0 and not t[:m.start()].rstrip().endswith("/"): d["tail"]=m.group("tail"); t=t[:m.start()].strip()
    m=UPRE.match(t)
    if m: d["pre"]=PRENORM[m.group("pre").lower()]; t=m.group("mod")
    if t.startswith("Cold Start ") and len(t)>12: d["cold"]=True; t=t[11:]
    m=CYL.match(t)
    if m: d["cyl"]=m.group("n"); t=m.group("rest")
    if not d.get("pre"):
        m=CONDRE.match(t)
        if m:
            g=m.groupdict()
            st=g["st1"] or g["st2"]
            if g["oc"]: st="Open"; g["circ"]="Circuit"
            if st=="/Open": st="Open"
            d["mod"]=g["mod"]; d["circ"]=bool(g["circ"]); d["cid"]=g["cid"]; d["state"]=st
            t=m.group("stem")
    t=re.sub(r"\s+-$","",t).strip()
    d["stem"],d["ids"]=ids(t)
    return d
