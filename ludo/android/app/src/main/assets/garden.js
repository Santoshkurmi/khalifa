import * as THREE from 'three';

// Static scenery still has real depth when the player rotates the board. Each
// shape is drawn as a single batch, with no per-frame simulation or extra lights.
export function phoneGarden(scene, ground) {
  const leaves = [], trunks = [], pines = [], lights = [], wire = [];
  const tau = Math.PI * 2;
  const green = [0x65b94e, 0x438f48, 0x7bc961, 0x57ab57, 0xffb2ce];
  const petals = [0xff718c, 0xffd166, 0xfff0e8, 0xbfa4ff, 0xff9f43];
  // Distribute the trees in two rings, leaving room for the closest camera angle.
  for (let i = 0; i < 32; i++) {
    const a = i * 2.39996, r = 23 + (i % 2) * 15 + 4 * Math.sin(i * 5);
    const x = r * Math.cos(a), z = r * Math.sin(a);
    const s = 1.25 + 0.42 * Math.cos(i * 8);
    trunks.push([x, 1.3*s, z, 0.35*s, 2.6*s, 0x855634]);
    if (i % 3 === 0) {
      pines.push([x, 2.9*s, z, 2*s, 3.3*s, 0x368456], [x, 4.4*s, z, 1.5*s, 3*s, 0x439961]);
    } else {
      leaves.push([x, 3.3*s, z, 2.15*s, 2.3*s, green[i % green.length]]);
      leaves.push([x + s, 2.9*s, z, 1.5*s, 1.6*s, green[i % green.length]]);
    }
  }
  for (let i = 0; i < 38; i++) {
    const a = i * 2.39996, r = 15.5 + (i % 7), s = 0.65 + 0.4 * Math.sin(i * 4);
    const stone = i % 4 === 0;
    leaves.push([r * Math.cos(a), 0.3, r * Math.sin(a), 1.4*s, s, stone ? 0xaaa59d : green[i % 4]]);
  }
  for (let i = 0; i < 112; i++) {
    const a = i * 2.39996, r = 13.3 + (i % 11) * 0.75;
    const x = r * Math.cos(a), z = r * Math.sin(a);
    trunks.push([x, 0.14, z, 0.028, 0.28, 0x437b31]);
    leaves.push([x, 0.32, z, 0.15, 0.12, petals[i % petals.length]]);
  }

  // Warm paper lanterns and a single continuous string of lights.
  const paper = [0xff694d, 0xffb04c, 0xffd35d, 0xff83a7];
  const poles = 8, radius = 14.2;
  const post = i => {
    const a = (i + 0.5) * tau / poles;
    return new THREE.Vector3(radius * Math.cos(a), 3.65, radius * Math.sin(a));
  };
  for (let i = 0; i < poles; i++) {
    const start = post(i), end = post(i+1);
    const { x, y, z } = start;
    trunks.push([x, y/2, z, 0.085, y, 0x563924]);
    trunks.push([x, y, z, 0.19, 0.11, 0x462617], [x, y-1, z, 0.19, 0.11, 0x462617]);
    lights.push([x, y-0.5, z, 0.42, 0.53, paper[i % paper.length]]);
    for (let j = 0; j < 10; j++) {
      const p = start.clone().lerp(end, j/10);
      p.y -= 0.85 * Math.sin(j * Math.PI / 10);
      wire.push(p);
      if (j) lights.push([p.x, p.y-0.06, p.z, 0.085, 0.105, 0xffda89]);
    }
  }

  const matrix = new THREE.Matrix4(), tint = new THREE.Color();
  function batch(geometry, items, material) {
    const mesh = new THREE.InstancedMesh(geometry, material, items.length);
    items.forEach(([x, y, z, width, height, color], i) => {
      mesh.setMatrixAt(i, matrix.makeScale(width, height, width).setPosition(x, y + ground, z));
      mesh.setColorAt(i, tint.set(color));
    });
    scene.add(mesh);
  }
  const matte = new THREE.MeshLambertMaterial();
  batch(new THREE.IcosahedronGeometry(1, 0), leaves, matte);
  batch(new THREE.ConeGeometry(1, 1, 7), pines, matte);
  batch(new THREE.CylinderGeometry(0.8, 1, 1, 5), trunks, matte);
  const paperMat = new THREE.MeshBasicMaterial();
  batch(new THREE.SphereGeometry(1, 8, 6), lights, paperMat);
  const string = new THREE.LineLoop(new THREE.BufferGeometry().setFromPoints(wire),
    new THREE.LineBasicMaterial({ color: 0x37281c }));
  string.position.y = ground;
  scene.add(string);

  // Only the day/night switch changes this material. No flicker or light passes.
  return { setNight(k) { paperMat.color.setScalar(0.8 + 0.6*k); } };
}
