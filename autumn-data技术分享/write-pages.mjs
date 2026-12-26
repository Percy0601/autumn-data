export default async ({ slidep, fs }) => {
  const deck = await slidep.open('autumn-data技术分享.pptx');
  const names = ['20.slide', '21.slide'];
  for (const name of names) {
    const { pageIndex, slideCount } = await deck.page.append({ dslFile: 'slides/' + name });
    const receipt = JSON.stringify({ source: name, pageIndex, slideCount });
    fs.appendFileSync('write-progress.jsonl', receipt + '\n');
    console.log(receipt);
  }
  return { written: names.length };
};
