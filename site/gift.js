// A download drops its parcel onto the ice beside Voima, who hops for joy.
const up = 'cubic-bezier(.2,.6,.4,1)', down = 'cubic-bezier(.5,0,.8,.5)';
const hop = [
  { easing: up },
  { offset: .12, transform: 'scale(1.06,.9)', easing: up },
  { offset: .42, transform: 'translateY(-26px) rotate(-5deg) scale(.98,1.04)', easing: down },
  { offset: .68, transform: 'scale(1.05,.93)', easing: up },
  { offset: .84, transform: 'translateY(-5px)', easing: down },
  {},
];
for (const edition of document.querySelectorAll('.editions article')) {
  const picture = edition.querySelector(':scope > div');
  edition.querySelector('a.download[href$=".apk"]')?.addEventListener('click', () => {
    // A second parcel lands where the first one was, and the first one makes room for it.
    for (const old of picture.querySelectorAll('.gift')) {
      old.animate([{}, { opacity: 0 }], 180).onfinish = () => old.remove();
    }
    const gift = document.createElement('i');
    gift.className = 'gift';
    gift.addEventListener('animationend', () => gift.remove());
    picture.append(gift);
    picture.querySelector('img').animate(hop, { duration: 950, delay: 280 });
  });
}
