import csv,statistics as st,sys
r=[x for x in csv.DictReader(open(sys.argv[1])) if x['status']=='Discharging']
s=float(r[0]['epoch']); r=[x for x in r if float(x['epoch'])>s+60]
w=[-int(x['current_ua'])*int(x['voltage_uv'])/1e12 for x in r]
print(sys.argv[1], len(r),'samples', round((float(r[-1]['epoch'])-float(r[0]['epoch']))/60,1),'min', 'mean W',round(st.mean(w),2),'median',round(st.median(w),2),'cap',r[0]['capacity'],'->',r[-1]['capacity'])
