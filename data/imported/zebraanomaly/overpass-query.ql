[out:json][timeout:900][bbox:55.6575144268,48.7970967460,55.9645030892,49.4204531440];
(
  way["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|pedestrian|footway|path|steps|cycleway|track|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$"];
  node["highway"="crossing"];
  node["crossing"];
  way["highway"="crossing"];
);
out body;
>;
out skel qt;
