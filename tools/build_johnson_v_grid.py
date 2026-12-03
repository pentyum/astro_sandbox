"""Tabulate Bessell V energy response using a Planck SED and the working ZGR dust curve."""
import argparse
import csv
import math
from pathlib import Path
import xml.etree.ElementTree as ET
import numpy as np

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("profile", help="SVO Generic/Bessell.V VOTable")
parser.add_argument("extinction", help="Zhang et al. extinction_curve.txt, wavelength in nm")
args = parser.parse_args()
resources = Path(__file__).resolve().parents[1] / "src/main/resources"
root = ET.parse(args.profile)
assert root.find(".//{*}PARAM[@name='filterID']").get("value")=="Generic/Bessell.V"
assert root.find(".//{*}PARAM[@name='DetectorType']").get("value")=="0"
points=np.array([[float(c.text) for c in row] for row in root.findall(".//{*}TR")])
wave=np.arange(points[0,0],points[-1,0]+1,1.)/10
response=np.interp(wave,points[:,0]/10,points[:,1])
curve=np.loadtxt(args.extinction,skiprows=1)
k=np.interp(wave,curve[:,0],curve[:,1])/np.interp(550.,curve[:,0],curve[:,1])

def weighted(t):
    x=1.438776877e7/(wave*t)
    return x,response/(wave**5*np.expm1(x))

_,solar=weighted(5772.)
with (resources/'passband-model.csv').open() as src, (resources/'johnson-v-model.csv').open('w') as out:
    print('T,V_surface,V_beam,Av1,Av2,Av4,Av8,Av16',file=out)
    for row in csv.DictReader(src):
        t=float(row['T']);x,w=weighted(t)
        ext=[-2.5*math.log10(np.sum(w*10**(-.4*k*a))/w.sum()) for a in (1,2,4,8,16)]
        values=[w.sum()/solar.sum(),np.sum(w*x/(-np.expm1(-x)))/w.sum(),*ext]
        print(row['T'],*(format(v,'.12g') for v in values),sep=',',file=out)
